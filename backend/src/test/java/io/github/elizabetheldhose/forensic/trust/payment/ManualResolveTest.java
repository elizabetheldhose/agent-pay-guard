package io.github.elizabetheldhose.forensic.trust.payment;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** The dev-only resolve path for MANUAL_REVIEW payments (switched on here explicitly; off by default). */
class ManualResolveTest extends PaymentTestSupport {

    @BeforeEach
    void setUp() throws Exception {
        manualResolve.enable();
        setUpUserAndMandate(5_000_000);
    }

    private UUID manualReviewPayment() throws Exception {
        UUID attempt = approvedAttempt();
        driveToManualReview(attempt);
        return attempt;
    }

    private MvcResult resolve(User who, UUID attempt, String body) throws Exception {
        return mockMvc.perform(post("/api/trust/payments/" + attempt + "/resolve").cookie(cookie(who.token()))
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body)).andReturn();
    }

    private static String body(String result, String note) {
        return "{\"result\":\"" + result + "\",\"note\":\"" + note + "\"}";
    }

    @Test
    void resolvingToSucceededSettlesThePaymentKeepsTheReservationAndIsLedgered() throws Exception {
        UUID attempt = manualReviewPayment();

        MvcResult result = resolve(user, attempt, body("SUCCEEDED", "checked the processor dashboard"));

        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(json(result).get("executionState").asText()).isEqualTo("SUCCEEDED");
        assertThat(executionState(attempt)).isEqualTo("SUCCEEDED");
        assertThat(outboxStatus(attempt)).isEqualTo("DONE");
        assertThat(spent(mandateId)).as("the money moved, so the reservation stays").isEqualTo(ONE_ITEM_TOTAL);
        assertThat(paymentLedger(user).stream().skip(paymentLedger(user).size() - 3))
                .containsExactly("PAYMENT_MANUAL_RESOLVED", "PAYMENT_SUCCEEDED", "PAYMENT_CART_CLEARED");
        assertThat(cartQty(user, "carrot")).as("the paid carrot left the cart").isZero();
        String payload = jdbc.queryForObject(
                "SELECT payload_json FROM ledger_entry WHERE user_id = ? AND type = 'PAYMENT_MANUAL_RESOLVED'",
                String.class, user.id());
        JsonNode resolved = objectMapper.readTree(payload);
        assertThat(resolved.get("from").asText()).isEqualTo("MANUAL_REVIEW");
        assertThat(resolved.get("to").asText()).isEqualTo("SUCCEEDED");
        assertThat(resolved.get("resolvedBy").asText()).isEqualTo("USER");
        assertThat(resolved.get("note").asText()).isEqualTo("checked the processor dashboard");
        assertLedgerChainValid(user);
    }

    @Test
    void resolvingToFailedReleasesTheReservationToTheWeekItWasReservedIn() throws Exception {
        UUID attempt = manualReviewPayment();
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);

        MvcResult result = resolve(user, attempt, body("FAILED", "processor shows no charge"));

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(executionState(attempt)).isEqualTo("FAILED");
        assertThat(spent(mandateId)).as("not paid, so the budget is returned").isZero();
        assertThat(paymentLedger(user).stream().skip(paymentLedger(user).size() - 2))
                .containsExactly("PAYMENT_MANUAL_RESOLVED", "PAYMENT_FAILED");
        assertThat(paymentLedger(user)).doesNotContain("PAYMENT_CART_CLEARED");
        assertThat(cartQty(user, "carrot")).as("not paid, so the cart is kept").isEqualTo(1);
        assertLedgerChainValid(user);
    }

    @Test
    void aPaymentThatIsNotInManualReviewCannotBeResolved() throws Exception {
        UUID pending = approvedAttempt();

        MvcResult result = resolve(user, pending, body("SUCCEEDED", ""));

        assertThat(result.getResponse().getStatus()).isEqualTo(409);
        assertThat(executionState(pending)).isEqualTo("PENDING");
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
        assertThat(paymentLedger(user)).doesNotContain("PAYMENT_MANUAL_RESOLVED");
    }

    @Test
    void aSecondResolveChangesNothing() throws Exception {
        UUID attempt = manualReviewPayment();
        assertThat(resolve(user, attempt, body("FAILED", "")).getResponse().getStatus()).isEqualTo(200);

        MvcResult again = resolve(user, attempt, body("SUCCEEDED", ""));

        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat(executionState(attempt)).isEqualTo("FAILED");
        assertThat(paymentLedger(user)).containsOnlyOnce("PAYMENT_MANUAL_RESOLVED");
    }

    @Test
    void anotherUsersPaymentIsNotFoundAndStaysInReview() throws Exception {
        UUID attempt = manualReviewPayment();
        User other = newUser();

        MvcResult result = resolve(other, attempt, body("SUCCEEDED", ""));

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThat(executionState(attempt)).isEqualTo("MANUAL_REVIEW");
    }

    @Test
    void aGuestIsRefused() throws Exception {
        UUID attempt = manualReviewPayment();

        MvcResult result = mockMvc.perform(post("/api/trust/payments/" + attempt + "/resolve")
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content(body("SUCCEEDED", ""))).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(executionState(attempt)).isEqualTo("MANUAL_REVIEW");
    }

    @Test
    void onlySucceededOrFailedIsAccepted() throws Exception {
        UUID attempt = manualReviewPayment();

        assertThat(resolve(user, attempt, body("CANCELLED", "")).getResponse().getStatus()).isEqualTo(400);
        assertThat(resolve(user, attempt, "{}").getResponse().getStatus()).isEqualTo(400);
        assertThat(resolve(user, attempt, body("FAILED", "x".repeat(201))).getResponse().getStatus()).isEqualTo(400);
        assertThat(executionState(attempt)).isEqualTo("MANUAL_REVIEW");
    }
}
