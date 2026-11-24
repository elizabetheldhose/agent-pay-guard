package io.github.elizabetheldhose.forensic.trust.payment;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A payment that SUCCEEDED takes the lines it paid for out of the user's cart, in the same transaction, whichever way
 * it got there (processor answer, status query after UNKNOWN, a person's decision). Anything added after the snapshot
 * stays. FAILED, declined and cancelled payments leave the cart alone so the user can try again.
 */
class PaymentClearsCartTest extends PaymentTestSupport {

    @BeforeEach
    void setUp() throws Exception {
        setUpUserAndMandate(5_000_000);   // a carrot in the cart
        product("beet", "Beet", 10_000, null, 50, true);
    }

    private long cartVersion() {
        return jdbc.queryForObject("SELECT version FROM cart WHERE user_id = ?", Long.class, user.id());
    }

    private JsonNode clearedEntry(UUID attempt) throws Exception {
        List<String> payloads = jdbc.queryForList("""
                SELECT payload_json FROM ledger_entry WHERE user_id = ? AND type = 'PAYMENT_CART_CLEARED'
                  AND payload_json LIKE ?
                """, String.class, user.id(), "%\"attemptId\":\"" + attempt + "\"%");
        assertThat(payloads).as("exactly one PAYMENT_CART_CLEARED for the payment").hasSize(1);
        return objectMapper.readTree(payloads.getFirst());
    }

    // ---- What leaves the cart --------------------------------------------------------------

    @Test
    void thePaidLinesLeaveTheCartAndTheLedgerSaysWhich() throws Exception {
        addItem(user.token(), "beet", 2);
        UUID attempt = approvedAttempt();
        long versionBefore = cartVersion();

        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(cartQty(user, "carrot")).isZero();
        assertThat(cartQty(user, "beet")).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart_item", Long.class)).isZero();
        assertThat(cartVersion()).as("a client with the old cart version cannot overwrite it").isGreaterThan(versionBefore);

        JsonNode entry = clearedEntry(attempt);
        assertThat(entry.get("snapshotId").asText()).isEqualTo(jdbc.queryForObject(
                "SELECT snapshot_id FROM payment_attempt WHERE id = ?", UUID.class, attempt).toString());
        JsonNode lines = entry.get("lines");
        assertThat(lines).hasSize(2);
        JsonNode beet = lines.get(0).get("slug").asText().equals("beet") ? lines.get(0) : lines.get(1);
        assertThat(beet.get("paidQty").asInt()).isEqualTo(2);
        assertThat(beet.get("cartQtyBefore").asInt()).isEqualTo(2);
        assertThat(beet.get("removedQty").asInt()).isEqualTo(2);
        assertThat(beet.get("cartQtyAfter").asInt()).isZero();
        assertThat(paymentLedger(user, attempt)).containsExactly("PAYMENT_EXECUTING", "PAYMENT_SUCCEEDED",
                "PAYMENT_CART_CLEARED");
        assertLedgerChainValid(user);
    }

    @Test
    void anythingAddedAfterTheSnapshotSurvives() throws Exception {
        UUID attempt = approvedAttempt();            // the snapshot holds 1 carrot
        addItem(user.token(), "beet", 1);            // added while the payment is in flight
        addItem(user.token(), "carrot", 2);          // 3 carrots in the cart now, 1 of them paid for

        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(cartQty(user, "beet")).as("not in the snapshot, so not paid for").isEqualTo(1);
        assertThat(cartQty(user, "carrot")).as("3 in the cart, 1 paid").isEqualTo(2);
        JsonNode carrot = clearedEntry(attempt).get("lines").get(0);
        assertThat(carrot.get("cartQtyBefore").asInt()).isEqualTo(3);
        assertThat(carrot.get("removedQty").asInt()).isEqualTo(1);
        assertThat(carrot.get("cartQtyAfter").asInt()).isEqualTo(2);
    }

    @Test
    void aLineThatIsAlreadyGoneFromTheCartIsNotTouchedAndIsLogged() throws Exception {
        UUID attempt = approvedAttempt();
        jdbc.update("DELETE FROM cart_item");        // the user emptied the cart while the payment was in flight

        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart_item", Long.class)).isZero();
        JsonNode carrot = clearedEntry(attempt).get("lines").get(0);
        assertThat(carrot.get("cartQtyBefore").asInt()).isZero();
        assertThat(carrot.get("removedQty").asInt()).isZero();
        assertThat(carrot.get("cartQtyAfter").asInt()).as("never below zero").isZero();
    }

    @Test
    void aUserWithNoCartRowStillGetsTheirPaymentSettled() throws Exception {
        UUID attempt = approvedAttempt();
        jdbc.update("DELETE FROM cart_item");
        jdbc.update("DELETE FROM cart");

        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(clearedEntry(attempt).get("lines").get(0).get("removedQty").asInt()).isZero();
        assertLedgerChainValid(user);
    }

    // ---- The routes to SUCCEEDED -----------------------------------------------------------

    @Test
    void aPaymentThatWasUnknownClearsTheCartOnlyWhenItIsReconciledToSucceeded() throws Exception {
        UUID attempt = approvedAttempt();
        fault("CHARGE_THEN_TIMEOUT", false);

        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("UNKNOWN");
        assertThat(cartQty(user, "carrot")).as("not known to be paid yet, so the cart is kept").isEqualTo(1);

        advance(Duration.ofSeconds(2));
        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(cartQty(user, "carrot")).isZero();
        assertThat(paymentLedger(user, attempt)).containsExactly("PAYMENT_EXECUTING", "PAYMENT_UNKNOWN",
                "PAYMENT_RECONCILED", "PAYMENT_CART_CLEARED");
    }

    @Test
    void aPaymentThatWasUnknownThenFailedKeepsTheCart() throws Exception {
        UUID attempt = approvedAttempt();
        fault("ERROR_500_NO_CHARGE", false);
        executor.pollOnce();
        assertThat(executionState(attempt)).isEqualTo("UNKNOWN");
        fault("DECLINE", false);
        advance(Duration.ofSeconds(2));

        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("FAILED");
        assertThat(cartQty(user, "carrot")).isEqualTo(1);
        assertThat(paymentLedger(user)).doesNotContain("PAYMENT_CART_CLEARED");
        // And the user can try again.
        assertDecision(decide(agent, attemptFor(mandateId, snapshot(agent))), "APPROVED", null);
    }

    @Test
    void aDeclinedPaymentKeepsTheCartAndCanBeRetried() throws Exception {
        UUID attempt = approvedAttempt();
        fault("DECLINE", false);

        executor.pollOnce();

        assertThat(executionState(attempt)).isEqualTo("FAILED");
        assertThat(cartQty(user, "carrot")).isEqualTo(1);
        assertThat(paymentLedger(user)).doesNotContain("PAYMENT_CART_CLEARED");
        UUID retry = approvedAttempt();
        executor.pollOnce();
        assertThat(executionState(retry)).isEqualTo("SUCCEEDED");
        assertThat(cartQty(user, "carrot")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"mandate", "agent"})
    void aCancelledPaymentKeepsTheCart(String kind) throws Exception {
        UUID attempt = approvedAttempt();

        userPost(user, "/api/trust/" + (kind.equals("mandate") ? "mandates/" + mandateId : "agents/" + agent.id())
                + "/revoke", 200);

        assertThat(executionState(attempt)).isEqualTo("CANCELLED");
        assertThat(cartQty(user, "carrot")).isEqualTo(1);
        assertThat(paymentLedger(user)).doesNotContain("PAYMENT_CART_CLEARED");
    }

    // ---- Repeat purchases are normal --------------------------------------------------------

    @Test
    void buyingTheSameProductAgainInALaterOrderIsAllowed() throws Exception {
        UUID first = approvedAttempt();
        executor.pollOnce();
        assertThat(executionState(first)).isEqualTo("SUCCEEDED");
        assertThat(cartQty(user, "carrot")).isZero();

        addItem(user.token(), "carrot", 1);          // the same product, a new order
        UUID second = approvedAttempt();
        executor.pollOnce();

        assertThat(executionState(second)).isEqualTo("SUCCEEDED");
        assertThat(cartQty(user, "carrot")).isZero();
        assertThat(spent(mandateId)).isEqualTo(2 * ONE_ITEM_TOTAL);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry WHERE type = 'PAYMENT_CART_CLEARED'",
                Long.class)).isEqualTo(2);
    }

    // ---- Lock order ------------------------------------------------------------------------

    /**
     * The clearing takes locks in the order attempt/outbox -> cart row -> cart lines -> ledger head. Cart writes take
     * cart row -> lines, and every ledger append takes the head last, so none of them can wait for each other in a
     * circle. Here a payment settles while the same user keeps adding to the cart and the gate keeps writing rejected
     * decisions to the ledger: nothing deadlocks, nothing is lost and the ledger chain verifies.
     */
    @Test
    void clearingRunsSafelyAlongsideCartWritesAndLedgerAppends() throws Exception {
        for (int round = 0; round < 5; round++) {
            ensureInCart(user, "carrot", 1);
            UUID attempt = approvedAttempt();
            // Requests the gate rejects on a stale timestamp: each writes a ledger entry, whatever the payment is doing.
            Attempt stale = attemptFor(mandateId, snapshot(agent)).withTimestamp(nowSeconds() - 3_600);

            List<Callable<Object>> work = new ArrayList<>();
            work.add(() -> executor.pollOnce());                                      // settles and clears the cart
            for (int i = 0; i < 6; i++) {
                work.add(() -> {                                                      // cart writes: row, then lines
                    addItem(user.token(), "beet", 1);
                    return "added";
                });
            }
            for (int i = 0; i < 4; i++) {
                work.add(() -> decide(agent, stale.withNonce(nonce())));              // ledger appends
            }
            runConcurrently(work);

            assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
            // Beets already in the cart when the snapshot was taken (earlier rounds) were paid for and are gone;
            // the six added while the payment settled were not in the snapshot, so all six are still there.
            assertThat(cartQty(user, "beet")).as("every beet added during the clearing is still there").isEqualTo(6);
            assertThat(cartQty(user, "carrot")).isZero();
            assertLedgerChainValid(user);
        }
    }
}
