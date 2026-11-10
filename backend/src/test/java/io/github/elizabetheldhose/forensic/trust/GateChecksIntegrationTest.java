package io.github.elizabetheldhose.forensic.trust;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * One test per gate check, passing and failing. The happy path passes every check; each other
 * test breaks exactly one thing and asserts that check is the one reported.
 */
class GateChecksIntegrationTest extends TrustTestSupport {
    private User user;
    private TestAgent agent;
    private String mandateId;

    @BeforeEach
    void setUp() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
        user = newUser();
        agent = registerAgent(user, "Grocery helper");
        mandateId = simpleMandate(user, agent, 100_000);
        addItem(user.token(), "carrot", 1);
    }

    // ---- Every check passes ----------------------------------------------------------------

    @Test
    void allChecksPassApprovesAndReservesInTheSameTransaction() throws Exception {
        JsonNode decision = decide(agent, attemptFor(mandateId, snapshot(agent)));

        assertDecision(decision, "APPROVED", null);
        assertThat(decision.get("remainingThisWeekPaise").asLong()).isEqualTo(100_000 - ONE_ITEM_TOTAL);
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
        String checks = jdbc.queryForObject(
                "SELECT payload_json FROM ledger_entry WHERE type = 'ATTEMPT_DECIDED'", String.class);
        for (String check : List.of("SIGNATURE", "IDEMPOTENCY", "TIMESTAMP", "NONCE", "MANDATE", "SNAPSHOT",
                "CATEGORY", "PRICE", "AVAILABILITY", "PER_ORDER_LIMIT", "WEEKLY_LIMIT", "SELLER", "ASK_ABOVE")) {
            assertThat(checks).contains("{\"check\":\"" + check + "\",\"result\":\"PASS\"}");
        }
    }

    // ---- 1. Signature ----------------------------------------------------------------------

    @Test
    void signatureFromAnotherKeyIsRejectedAndNothingIsStored() throws Exception {
        TestAgent impostor = new TestAgent(agent.id(),
                java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair());
        Attempt attempt = attemptFor(mandateId, snapshot(agent));

        HttpResponse<String> response = submit(impostor, "key-impostor-1", attempt);

        assertThat(response.statusCode()).isEqualTo(401);
        assertDecision(objectMapper.readTree(response.body()), "REJECTED", "SIGNATURE");
        assertThat(attemptCount()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry WHERE type = 'ATTEMPT_DECIDED'",
                Long.class)).isZero();
    }

    @Test
    void revokedAgentKeyIsRejected() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent));
        userPost(user, "/api/trust/agents/" + agent.id() + "/revoke", 200);

        assertThat(submit(agent, "key-revoked-1", attempt).statusCode()).isEqualTo(401);
    }

    @Test
    void agentThatIsNotTheMandatesAgentIsRejected() throws Exception {
        TestAgent other = registerAgent(user, "Other helper");
        Snapshot snapshot = snapshot(agent);

        HttpResponse<String> response = submit(other, "key-other-1", attemptFor(mandateId, snapshot));

        assertThat(response.statusCode()).isEqualTo(401);
        assertDecision(objectMapper.readTree(response.body()), "REJECTED", "SIGNATURE");
    }

    // ---- 3. Timestamp (nonce: ReplayAndSignatureTest) --------------------------------------

    @Test
    void timestampOlderThanTwoMinutesIsRejected() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent)).withTimestamp(nowSeconds() - 121);

        assertDecision(decide(agent, attempt), "REJECTED", "STALE_TIMESTAMP");
        assertThat(spent(mandateId)).isZero();
    }

    @Test
    void timestampWithinTwoMinutesPasses() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent)).withTimestamp(nowSeconds() - 110);

        assertDecision(decide(agent, attempt), "APPROVED", null);
    }

    // ---- 4. Mandate (revoked/expired: MandateLifecycleTest) --------------------------------

    @Test
    void currencyOtherThanTheMandatesIsRejected() throws Exception {
        assertDecision(decide(agent, attemptFor(mandateId, snapshot(agent)).withCurrency("USD")), "REJECTED", "MANDATE");
    }

    // ---- 5. Snapshot -----------------------------------------------------------------------

    @Test
    void anotherUsersSnapshotIsRejected() throws Exception {
        User stranger = newUser();
        TestAgent strangerAgent = registerAgent(stranger, "Stranger helper");
        addItem(stranger.token(), "carrot", 1);
        Snapshot theirs = snapshot(strangerAgent);

        JsonNode decision = decide(agent, attemptFor(mandateId, theirs));

        assertDecision(decision, "REJECTED", "SNAPSHOT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_attempt WHERE snapshot_id IS NOT NULL",
                Long.class)).as("another user's snapshot is never linked").isZero();
    }

    @Test
    void snapshotHashThatDoesNotMatchIsRejected() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent)).withSnapshotHash("0".repeat(64));

        assertDecision(decide(agent, attempt), "REJECTED", "SNAPSHOT");
    }

    @Test
    void snapshotAlreadyApprovedIsRejected() throws Exception {
        Snapshot snapshot = snapshot(agent);
        assertDecision(decide(agent, attemptFor(mandateId, snapshot)), "APPROVED", null);

        assertDecision(decide(agent, attemptFor(mandateId, snapshot)), "REJECTED", "SNAPSHOT");
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
    }

    // ---- 6. Category -----------------------------------------------------------------------

    @Test
    void lineInACategoryNotAllowedIsRejected() throws Exception {
        productOf("chips", 5_000, "snacks", "Limely Fresh");
        addItem(user.token(), "chips", 1);

        assertDecision(decide(agent, attemptFor(mandateId, snapshot(agent))), "REJECTED", "CATEGORY");
    }

    // ---- 7. Price --------------------------------------------------------------------------

    @Test
    void amountDifferentFromTheSnapshotTotalIsRejected() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent));

        assertDecision(decide(agent, attempt.withAmount(attempt.amountPaise() - 900)), "REJECTED", "PRICE_MISMATCH");
        assertDecision(decide(agent, attempt.withAmount(attempt.amountPaise() + 100).withNonce(nonce())),
                "REJECTED", "PRICE_MISMATCH");
    }

    @Test
    void catalogPriceChangedAfterTheSnapshotIsRejected() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent));
        jdbc.update("UPDATE product SET price_paise = 10500 WHERE slug = 'carrot'");

        assertDecision(decide(agent, attempt), "REJECTED", "PRICE_MISMATCH");
    }

    // ---- 7b. Availability ------------------------------------------------------------------

    @Test
    void productNoLongerSoldIsRejected() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent));
        jdbc.update("UPDATE product SET active = FALSE WHERE slug = 'carrot'");

        assertDecision(decide(agent, attempt), "REJECTED", "PRODUCT_UNAVAILABLE");
    }

    @Test
    void stockBelowTheSnapshotQuantityIsRejected() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent));
        jdbc.update("UPDATE product SET stock_qty = 0 WHERE slug = 'carrot'");

        assertDecision(decide(agent, attempt), "REJECTED", "PRODUCT_UNAVAILABLE");
    }

    // ---- 8. Per-order limit ----------------------------------------------------------------

    @Test
    void amountAboveThePerOrderLimitIsRejected() throws Exception {
        TestAgent tight = registerAgent(user, "Tight helper");
        String tightMandate = approveMandate(user, tight, 100_000, ONE_ITEM_TOTAL - 1, 0, List.of("vegetables"),
                List.of(limelyFreshId()), true).get("id").asText();

        assertDecision(decide(tight, attemptFor(tightMandate, snapshot(tight))), "REJECTED", "PER_ORDER_LIMIT");
    }

    @Test
    void amountEqualToThePerOrderLimitPasses() throws Exception {
        TestAgent exact = registerAgent(user, "Exact helper");
        String exactMandate = approveMandate(user, exact, 100_000, ONE_ITEM_TOTAL, ONE_ITEM_TOTAL,
                List.of("vegetables"), List.of(limelyFreshId()), true).get("id").asText();

        assertDecision(decide(exact, attemptFor(exactMandate, snapshot(exact))), "APPROVED", null);
    }

    // ---- 9. Weekly limit -------------------------------------------------------------------

    @Test
    void amountThatWouldExceedTheWeeklyLimitIsRejectedWithoutReserving() throws Exception {
        TestAgent weekly = registerAgent(user, "Weekly helper");
        String weeklyMandate = simpleMandate(user, weekly, ONE_ITEM_TOTAL * 2);
        assertDecision(decide(weekly, attemptFor(weeklyMandate, snapshot(weekly))), "APPROVED", null);
        assertDecision(decide(weekly, attemptFor(weeklyMandate, snapshot(weekly))), "APPROVED", null);

        JsonNode third = decide(weekly, attemptFor(weeklyMandate, snapshot(weekly)));

        assertDecision(third, "REJECTED", "WEEKLY_LIMIT");
        assertThat(third.get("remainingThisWeekPaise").asLong()).isZero();
        assertThat(spent(weeklyMandate)).isEqualTo(ONE_ITEM_TOTAL * 2);
    }

    // ---- 10. Seller and ask-above ----------------------------------------------------------

    @Test
    void sellerNotYetApprovedNeedsTheUserAndReservesNothing() throws Exception {
        productOf("beans", 10_000, "vegetables", "GreenCart Traders");
        jdbc.update("DELETE FROM cart_item");
        addItem(user.token(), "beans", 1);

        JsonNode decision = decide(agent, attemptFor(mandateId, snapshot(agent)));

        assertDecision(decision, "NEEDS_USER", "NEW_SELLER");
        assertThat(spent(mandateId)).isZero();
    }

    @Test
    void newSellerIsFineWhenTheMandateDoesNotAskForSellers() throws Exception {
        productOf("beans", 10_000, "vegetables", "GreenCart Traders");
        jdbc.update("DELETE FROM cart_item");
        addItem(user.token(), "beans", 1);
        TestAgent open = registerAgent(user, "Open helper");
        String openMandate = approveMandate(user, open, 100_000, 100_000, 100_000, List.of("vegetables"),
                List.of(), false).get("id").asText();

        assertDecision(decide(open, attemptFor(openMandate, snapshot(open))), "APPROVED", null);
    }

    @Test
    void amountAboveAskAboveNeedsTheUser() throws Exception {
        TestAgent asks = registerAgent(user, "Asking helper");
        String askMandate = approveMandate(user, asks, 100_000, 50_000, ONE_ITEM_TOTAL - 1, List.of("vegetables"),
                List.of(limelyFreshId()), true).get("id").asText();

        JsonNode decision = decide(asks, attemptFor(askMandate, snapshot(asks)));

        assertDecision(decision, "NEEDS_USER", "ASK_ABOVE");
        assertThat(spent(askMandate)).isZero();
    }

    @Test
    void decisionsAreStoredWithTheirAttempt() throws Exception {
        clock.set(clock.instant());
        JsonNode decision = decide(agent, attemptFor(mandateId, snapshot(agent)));
        clock.set(clock.instant().plus(Duration.ofSeconds(1)));

        assertThat(jdbc.queryForObject("SELECT state FROM payment_attempt WHERE id = ?::uuid", String.class,
                decision.get("attemptId").asText())).isEqualTo("APPROVED");
    }
}
