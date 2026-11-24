package io.github.elizabetheldhose.forensic.trust.payment;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** With the default configuration the resolve route does not exist: a signed-in user cannot settle anything. */
class ManualResolveDisabledTest extends PaymentTestSupport {

    @Test
    void theRouteDoesNotExistByDefault() throws Exception {
        setUpUserAndMandate(5_000_000);
        UUID attempt = approvedAttempt();
        jdbc.update("UPDATE payment_attempt SET execution_state = 'MANUAL_REVIEW' WHERE id = ?", attempt);

        MvcResult result = mockMvc.perform(post("/api/trust/payments/" + attempt + "/resolve")
                .cookie(cookie(user.token())).contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"result\":\"SUCCEEDED\",\"note\":\"\"}")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThat(executionState(attempt)).isEqualTo("MANUAL_REVIEW");
    }
}
