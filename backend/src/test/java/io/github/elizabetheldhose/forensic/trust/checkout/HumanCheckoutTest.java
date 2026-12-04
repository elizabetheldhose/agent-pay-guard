package io.github.elizabetheldhose.forensic.trust.checkout;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * A signed-in user paying for their whole cart: no mandate, no signature, but the same exactly-once pipeline,
 * the same one-unresolved-payment rule and the same ledger as an agent payment.
 */
class HumanCheckoutTest extends CheckoutTestSupport {

    @BeforeEach
    void setUp() throws Exception {
        setUpUserAndMandate(5_000_000);   // user, an agent with a mandate, one carrot (13900 with fees) in the cart
    }

    // ---- Pay the whole cart ----------------------------------------------------------------

    @Test
    void payingTheWholeCartMakesAnOrderClearsTheCartAndWritesAValidLedgerChain() throws Exception {
        product("beet", "Beet", 5_000, null, 50, true);
        addItem(user.token(), "beet", 2);                                    // 10000 + 2*5000 = 20000 (free delivery)
        JsonNode preview = json(getAs(user, "/api/checkout"));
        long total = preview.get("cart").get("bill").get("toPayPaise").asLong();
        assertThat(preview.get("blocker").isNull()).isTrue();

        UUID payment = payOk(user, total);
        assertThat(executionState(payment)).isEqualTo("PENDING");
        assertThat(payer(payment)).isEqualTo("USER");
        assertThat(jdbc.queryForObject("SELECT agent_id IS NULL AND mandate_id IS NULL AND reserved_period_start IS NULL "
                + "FROM payment_attempt WHERE id = ?", Boolean.class, payment)).isTrue();

        executor.pollOnce();

        assertThat(executionState(payment)).isEqualTo("SUCCEEDED");
        assertThat(succeededChargesFor(payment)).isEqualTo(1);
        assertThat(cartQty(user, "carrot")).isZero();
        assertThat(cartQty(user, "beet")).isZero();
        assertThat(ledgerOf(user, payment)).containsExactly("CHECKOUT_STARTED", "PAYMENT_EXECUTING",
                "PAYMENT_SUCCEEDED", "PAYMENT_CART_CLEARED");
        assertThat(jdbc.queryForList("SELECT payload_json FROM ledger_entry WHERE user_id = ? AND payload_json LIKE ?",
                String.class, user.id(), "%\"attemptId\":\"" + payment + "\"%"))
                .allSatisfy(payload -> assertThat(payload).contains("\"payer\":\"USER\"")
                        .doesNotContain("agentId").doesNotContain("mandateId"));
        assertThat(spent(mandateId)).as("a person's payment never touches an agent's weekly budget").isZero();
        assertLedgerChainValid(user);

        JsonNode orders = json(getAs(user, "/api/orders"));
        assertThat(orders.get("orders")).hasSize(1);
        assertThat(orders.get("orders").get(0).get("id").asText()).isEqualTo(payment.toString());
        assertThat(orders.get("orders").get(0).get("totalPaise").asLong()).isEqualTo(total);
    }

    @Test
    void theCheckoutPaymentCanBePolledByItsOwner() throws Exception {
        UUID payment = payOk(user, ONE_ITEM_TOTAL);
        assertThat(json(getAs(user, "/api/checkout/payments/" + payment)).get("executionState").asText())
                .isEqualTo("PENDING");
        executor.pollOnce();
        assertThat(json(getAs(user, "/api/checkout/payments/" + payment)).get("executionState").asText())
                .isEqualTo("SUCCEEDED");
    }

    // ---- Idempotency -----------------------------------------------------------------------

    @Test
    void theSameKeyAgainReturnsTheSamePaymentAndNeverCreatesASecond() throws Exception {
        String key = newKey();
        MvcResult first = pay(user, key, ONE_ITEM_TOTAL);
        MvcResult second = pay(user, key, ONE_ITEM_TOTAL);

        assertThat(first.getResponse().getStatus()).isEqualTo(202);
        assertThat(second.getResponse().getStatus()).isEqualTo(202);
        assertThat(json(second).get("paymentId").asText()).isEqualTo(json(first).get("paymentId").asText());
        assertThat(attempts()).isEqualTo(1);

        executor.pollOnce();
        // A refresh after the payment succeeded (the cart is empty now) still answers with the same payment.
        MvcResult afterPaid = pay(user, key, ONE_ITEM_TOTAL);
        assertThat(afterPaid.getResponse().getStatus()).isEqualTo(202);
        assertThat(json(afterPaid).get("executionState").asText()).isEqualTo("SUCCEEDED");
        assertThat(attempts()).isEqualTo(1);
        assertThat(processorCharges()).hasSize(1);
    }

    @Test
    void aDoubleClickThatArrivesAtTheSameTimeStillMakesOnePayment() throws Exception {
        String key = newKey();
        List<Callable<MvcResult>> clicks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            clicks.add(() -> pay(user, key, ONE_ITEM_TOTAL));
        }
        List<MvcResult> results = runConcurrently(clicks);

        assertThat(results).allSatisfy(r -> assertThat(r.getResponse().getStatus())
                .as(r.getResponse().getContentAsString()).isEqualTo(202));
        assertThat(results.stream().map(r -> {
            try {
                return json(r).get("paymentId").asText();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).distinct()).hasSize(1);
        assertThat(attempts()).isEqualTo(1);
        executor.pollOnce();
        assertThat(processorCharges()).hasSize(1);
    }

    @Test
    void twoTabsWithDifferentKeysStillMakeOnePayment() throws Exception {
        List<Callable<MvcResult>> clicks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            clicks.add(() -> pay(user, newKey(), ONE_ITEM_TOTAL));
        }
        List<MvcResult> results = runConcurrently(clicks);

        long accepted = results.stream().filter(r -> r.getResponse().getStatus() == 202).count();
        long refused = results.stream().filter(r -> r.getResponse().getStatus() == 409).count();
        assertThat(accepted).isEqualTo(1);
        assertThat(refused).isEqualTo(5);
        assertThat(attempts()).isEqualTo(1);
        executor.pollOnce();
        assertThat(processorCharges()).hasSize(1);
        assertLedgerChainValid(user);
    }

    @Test
    void theSameRawKeyFromTwoUsersMakesTwoIndependentPayments() throws Exception {
        User other = newUser();
        addItem(other.token(), "carrot", 1);
        String key = newKey();

        MvcResult mine = pay(user, key, ONE_ITEM_TOTAL);
        MvcResult theirs = pay(other, key, ONE_ITEM_TOTAL);

        assertThat(mine.getResponse().getStatus()).isEqualTo(202);
        assertThat(theirs.getResponse().getStatus()).isEqualTo(202);
        assertThat(json(mine).get("paymentId").asText()).isNotEqualTo(json(theirs).get("paymentId").asText());
        assertThat(attempts()).isEqualTo(2);
    }

    @Test
    void aMissingOrMalformedKeyOrTotalIsRejectedAndStoresNothing() throws Exception {
        problem(pay(user, null, ONE_ITEM_TOTAL), 400, "invalid_request");
        problem(pay(user, "short", ONE_ITEM_TOTAL), 400, "invalid_request");
        problem(pay(user, newKey(), null), 400, "invalid_request");
        assertThat(attempts()).isZero();
    }

    // ---- One unresolved payment per user, both ways ----------------------------------------

    @Test
    void checkoutIsRefusedWhileAnAgentPaymentIsUnknown() throws Exception {
        UUID agentPayment = approvedAttempt();
        fault("ERROR_500_NO_CHARGE", true);
        executor.pollOnce();
        clearFault();
        assertThat(executionState(agentPayment)).isEqualTo("UNKNOWN");

        JsonNode preview = json(getAs(user, "/api/checkout"));
        assertThat(preview.get("blocker").get("code").asText()).isEqualTo("payment_in_progress");
        assertThat(preview.get("blocker").get("payer").asText()).isEqualTo("AGENT");
        assertThat(preview.get("blocker").get("executionState").asText()).isEqualTo("UNKNOWN");

        JsonNode refused = problem(pay(user, newKey(), ONE_ITEM_TOTAL), 409, "payment_in_progress");
        assertThat(refused.get("detail").asText()).isEqualTo("Your previous payment is still being confirmed.");
        assertThat(attempts()).as("nothing was stored for the refused checkout").isEqualTo(1);
    }

    @Test
    void checkoutIsRefusedWhileAnAgentPaymentNeedsManualReview() throws Exception {
        UUID agentPayment = approvedAttempt();
        driveToManualReview(agentPayment);

        problem(pay(user, newKey(), ONE_ITEM_TOTAL), 409, "payment_in_progress");
    }

    @Test
    void theAgentIsRefusedWhileAHumanPaymentIsUnresolved() throws Exception {
        Snapshot snapshot = snapshot(agent);
        UUID payment = payOk(user, ONE_ITEM_TOTAL);                       // PENDING: not settled
        assertThat(executionState(payment)).isEqualTo("PENDING");

        JsonNode decision = decide(agent, attemptFor(mandateId, snapshot));

        assertDecision(decision, "REJECTED", "PAYMENT_IN_PROGRESS");
        assertThat(decision.get("reason").asText()).isEqualTo("Your previous payment is still being confirmed.");
        assertThat(spent(mandateId)).as("nothing was reserved for the refused agent payment").isZero();
    }

    @Test
    void aSecondCheckoutIsRefusedWhileTheFirstIsUnknownAndItsPreviewShowsTheBlocker() throws Exception {
        UUID payment = payOk(user, ONE_ITEM_TOTAL);
        fault("CHARGE_THEN_TIMEOUT", false);
        executor.pollOnce();
        assertThat(executionState(payment)).isEqualTo("UNKNOWN");

        JsonNode blocker = json(getAs(user, "/api/checkout")).get("blocker");
        assertThat(blocker.get("payer").asText()).isEqualTo("USER");
        assertThat(blocker.get("paymentId").asText()).isEqualTo(payment.toString());
        problem(pay(user, newKey(), ONE_ITEM_TOTAL), 409, "payment_in_progress");
    }

    @Test
    void anUnknownHumanPaymentIsReconciledByTheSamePathAsAnAgentPayment() throws Exception {
        freezeClock();
        UUID payment = payOk(user, ONE_ITEM_TOTAL);
        fault("CHARGE_THEN_TIMEOUT", false);
        executor.pollOnce();
        assertThat(executionState(payment)).isEqualTo("UNKNOWN");
        advance(Duration.ofSeconds(61));

        executor.pollOnce();

        assertThat(executionState(payment)).isEqualTo("SUCCEEDED");
        assertThat(succeededChargesFor(payment)).as("charged exactly once").isEqualTo(1);
        assertThat(ledgerOf(user, payment)).containsExactly("CHECKOUT_STARTED", "PAYMENT_EXECUTING",
                "PAYMENT_UNKNOWN", "PAYMENT_RECONCILED", "PAYMENT_CART_CLEARED");
        assertThat(cartQty(user, "carrot")).isZero();
        assertLedgerChainValid(user);
    }

    @Test
    void aHumanPaymentThatNeedsManualReviewCanBeSettledAndThenTheUserCanPayAgain() throws Exception {
        manualResolve.enable();
        UUID payment = payOk(user, ONE_ITEM_TOTAL);
        driveToManualReview(payment);
        problem(pay(user, newKey(), ONE_ITEM_TOTAL), 409, "payment_in_progress");

        MvcResult failed = mockMvc.perform(post("/api/trust/payments/" + payment + "/resolve")
                .cookie(cookie(user.token())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"result\":\"FAILED\",\"note\":\"not paid\"}")).andReturn();

        assertThat(failed.getResponse().getStatus()).as(failed.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(executionState(payment)).isEqualTo("FAILED");
        assertThat(cartQty(user, "carrot")).isEqualTo(1);
        assertThat(paymentLedger(user, payment)).endsWith("PAYMENT_MANUAL_RESOLVED", "PAYMENT_FAILED");
        assertLedgerChainValid(user);
        assertThat(payOk(user, ONE_ITEM_TOTAL)).isNotEqualTo(payment);
    }

    // ---- FAILED keeps the cart -------------------------------------------------------------

    @Test
    void aDeclinedPaymentFailsKeepsTheCartAndCanBeRetriedWithANewKey() throws Exception {
        String key = newKey();
        MvcResult first = pay(user, key, ONE_ITEM_TOTAL);
        UUID payment = UUID.fromString(json(first).get("paymentId").asText());
        fault("DECLINE", false);

        executor.pollOnce();

        assertThat(executionState(payment)).isEqualTo("FAILED");
        assertThat(cartQty(user, "carrot")).as("the cart is kept").isEqualTo(1);
        assertThat(ledgerOf(user, payment)).containsExactly("CHECKOUT_STARTED", "PAYMENT_EXECUTING", "PAYMENT_FAILED");
        assertThat(jdbc.queryForObject("SELECT payload_json FROM ledger_entry WHERE user_id = ? AND type = 'PAYMENT_FAILED'",
                String.class, user.id())).contains("\"releasedPaise\":0");
        assertThat(json(getAs(user, "/api/orders")).get("orders")).as("a failed payment is not an order").isEmpty();
        assertThat(json(getAs(user, "/api/checkout")).get("blocker").isNull()).as("Pay is offered again").isTrue();

        // The same key replays the failure; it does not try again.
        MvcResult replay = pay(user, key, ONE_ITEM_TOTAL);
        assertThat(json(replay).get("executionState").asText()).isEqualTo("FAILED");
        assertThat(attempts()).isEqualTo(1);

        // A new key is a new attempt, and now it succeeds.
        UUID retry = payOk(user, ONE_ITEM_TOTAL);
        executor.pollOnce();
        assertThat(retry).isNotEqualTo(payment);
        assertThat(executionState(retry)).isEqualTo("SUCCEEDED");
        assertThat(cartQty(user, "carrot")).isZero();
        assertLedgerChainValid(user);
    }

    // ---- Refusals that store nothing -------------------------------------------------------

    @Test
    void anEmptyCartIsRefused() throws Exception {
        UUID payment = payOk(user, ONE_ITEM_TOTAL);
        executor.pollOnce();
        assertThat(executionState(payment)).isEqualTo("SUCCEEDED");

        problem(pay(user, newKey(), ONE_ITEM_TOTAL), 422, "cart_empty");
        assertThat(attempts()).isEqualTo(1);
    }

    @Test
    void aCartThatChangedSinceTheUserSawItIsRefused() throws Exception {
        addItem(user.token(), "carrot", 1);          // the user saw 13900; the cart is 2 carrots = 20900 now

        problem(pay(user, newKey(), ONE_ITEM_TOTAL), 409, "cart_changed");
        assertThat(attempts()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart_snapshot", Long.class)).isZero();
        assertThat(cartQty(user, "carrot")).isEqualTo(2);
    }

    @Test
    void checkoutIsRefusedWhileAnAssistantTaskIsWorkingOnTheCart() throws Exception {
        for (String state : List.of("RUNNING", "AWAITING_USER", "PAYING")) {
            jdbc.update("DELETE FROM assistant_task");
            insertTask(state);

            JsonNode blocker = json(getAs(user, "/api/checkout")).get("blocker");
            assertThat(blocker.get("code").asText()).as(state).isEqualTo("assistant_task_active");
            JsonNode refused = problem(pay(user, newKey(), ONE_ITEM_TOTAL), 409, "assistant_task_active");
            assertThat(refused.get("detail").asText()).isEqualTo("Limely Assistant is working on your cart.");
        }
        assertThat(attempts()).isZero();

        jdbc.update("DELETE FROM assistant_task");
        insertTask("DONE");
        assertThat(pay(user, newKey(), ONE_ITEM_TOTAL).getResponse().getStatus())
                .as("a finished task does not block").isEqualTo(202);
    }

    private void insertTask(String state) {
        jdbc.update("""
                INSERT INTO assistant_task (id, user_id, agent_id, mandate_id, message, state, created_at, updated_at, deadline_at)
                VALUES (?, ?, ?::uuid, ?::uuid, 'restock', ?, now(), now(), now() + interval '10 minutes')
                """, UUID.randomUUID(), user.id(), agent.id().toString(), mandateId, state);
    }

    @Test
    void guestsAreRefusedAndAnotherUsersPaymentCannotBeSeen() throws Exception {
        MvcResult guest = mockMvc.perform(post("/api/checkout").contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", newKey()).content("{\"expectedTotalPaise\":13900}")).andReturn();
        assertThat(guest.getResponse().getStatus()).isEqualTo(401);

        UUID payment = payOk(user, ONE_ITEM_TOTAL);
        User other = newUser();
        assertThat(getAs(other, "/api/checkout/payments/" + payment).getResponse().getStatus()).isEqualTo(404);
        assertThat(getAs(user, "/api/checkout/payments/" + payment).getResponse().getStatus()).isEqualTo(200);
    }

    // ---- The database shape ----------------------------------------------------------------

    @Test
    void thePayerShapeIsEnforcedByTheDatabase() {
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO payment_attempt (idempotency_key, user_id, agent_id, mandate_id, amount_paise, payload_hash,
                                             state, created_at, payer)
                VALUES ('u:mixed-shape', ?, ?::uuid, NULL, 100, decode(repeat('00', 32), 'hex'), 'RECEIVED', now(), 'USER')
                """, user.id(), agent.id().toString())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO payment_attempt (idempotency_key, user_id, agent_id, mandate_id, amount_paise, payload_hash,
                                             state, created_at, payer)
                VALUES ('agent-without-mandate', ?, NULL, NULL, 100, decode(repeat('00', 32), 'hex'), 'RECEIVED', now(), 'AGENT')
                """, user.id())).isInstanceOf(DataIntegrityViolationException.class);
    }
}
