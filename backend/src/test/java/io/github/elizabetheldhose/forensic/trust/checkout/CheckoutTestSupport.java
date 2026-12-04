package io.github.elizabetheldhose.forensic.trust.checkout;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentTestSupport;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Helpers for human checkout and Orders tests: a person paying through the real API, the real executor and processor. */
abstract class CheckoutTestSupport extends PaymentTestSupport {

    protected static String newKey() {
        return UUID.randomUUID().toString();
    }

    protected MvcResult pay(User who, String key, Long expectedTotal) throws Exception {
        var request = post("/api/checkout").cookie(cookie(who.token())).contentType(MediaType.APPLICATION_JSON)
                .content("{" + (expectedTotal == null ? "" : "\"expectedTotalPaise\":" + expectedTotal) + "}");
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return mockMvc.perform(request).andReturn();
    }

    /** Pays with a fresh key for the given total; expects it to be accepted; returns the payment id. */
    protected UUID payOk(User who, long expectedTotal) throws Exception {
        MvcResult result = pay(who, newKey(), expectedTotal);
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(202);
        return UUID.fromString(json(result).get("paymentId").asText());
    }

    protected MvcResult getAs(User who, String path) throws Exception {
        return mockMvc.perform(get(path).cookie(cookie(who.token()))).andReturn();
    }

    protected JsonNode problem(MvcResult result, int status, String code) throws Exception {
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(status);
        JsonNode body = json(result);
        assertThat(body.get("code").asText()).isEqualTo(code);
        return body;
    }

    /** Ledger types of one payment of one user, in chain order (CHECKOUT_STARTED and PAYMENT_*). */
    protected List<String> ledgerOf(User who, UUID payment) {
        return jdbc.queryForList("""
                        SELECT type FROM ledger_entry WHERE user_id = ? AND payload_json LIKE ? ORDER BY seq
                        """, String.class, who.id(), "%\"attemptId\":\"" + payment + "\"%");
    }

    protected String payer(UUID payment) {
        return jdbc.queryForObject("SELECT payer FROM payment_attempt WHERE id = ?", String.class, payment);
    }

    protected long attempts() {
        return jdbc.queryForObject("SELECT count(*) FROM payment_attempt", Long.class);
    }
}
