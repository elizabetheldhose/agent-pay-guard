package io.github.elizabetheldhose.forensic.trust;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * askAbovePaise must not exceed perOrderLimitPaise, otherwise gate check 8 (ASK_ABOVE) could never
 * be reached. Enforced twice: by MandateService (400) and by a CHECK constraint on mandate (V4).
 */
class MandateValidationTest extends TrustTestSupport {
    private static final String ZERO_HASH = "0".repeat(64);

    private MvcResult postJson(User user, String path, String body) throws Exception {
        return mockMvc.perform(post(path).cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
    }

    @Test
    void serviceRejectsAskAbovePerOrderOnPreviewAndCreate() throws Exception {
        categoryId("vegetables");
        User user = newUser();
        TestAgent agent = registerAgent(user, "bot");
        // weekly 100000, perOrder 50000, askAbove 50001: one paisa too high.
        String preview = mandateBody(agent, 100_000, 50_000, 50_001, List.of("vegetables"), List.of(), true, 7, null);
        String create = mandateBody(agent, 100_000, 50_000, 50_001, List.of("vegetables"), List.of(), true, 7, ZERO_HASH);

        for (MvcResult result : List.of(postJson(user, "/api/trust/mandates/preview", preview),
                postJson(user, "/api/trust/mandates", create))) {
            assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(400);
            assertThat(result.getResponse().getContentAsString())
                    .contains("askAbovePaise must be between 0 and the per-order limit.");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mandate", Long.class)).isZero();
    }

    @Test
    void mandateWithAskAboveEqualToPerOrderIsAccepted() throws Exception {
        categoryId("vegetables");
        User user = newUser();
        TestAgent agent = registerAgent(user, "bot");

        var mandate = approveMandate(user, agent, 100_000, 50_000, 50_000, List.of("vegetables"), List.of(), true);

        assertThat(mandate.get("perOrderLimitPaise").asLong()).isEqualTo(50_000);
        assertThat(mandate.get("askAbovePaise").asLong()).isEqualTo(50_000);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mandate", Long.class)).isEqualTo(1L);
    }

    @Test
    void databaseRejectsAskAbovePerOrderWhenTheServiceIsBypassed() throws Exception {
        User user = newUser();
        TestAgent agent = registerAgent(user, "bot");

        // Control: the same row with askAbove == perOrder inserts fine, so only the rule can fail below.
        insertMandateRow(user, agent.id(), 50_000, 100_000, 50_000);
        jdbc.update("DELETE FROM mandate");

        assertThatThrownBy(() -> insertMandateRow(user, agent.id(), 50_000, 100_000, 50_001))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("violates check constraint")
                .hasMessageContaining("mandate");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mandate", Long.class)).isZero();
    }

    private void insertMandateRow(User user, UUID agentId, long perOrder, long weekly, long askAbove) {
        jdbc.update("""
                INSERT INTO mandate (user_id, agent_id, status, currency, per_order_limit_paise, weekly_limit_paise,
                                     ask_above_paise, allowed_categories, allowed_seller_ids,
                                     new_seller_requires_approval, valid_from, valid_until, consent_text,
                                     consent_hash, approved_at, created_at)
                VALUES (?, ?, 'ACTIVE', 'INR', ?, ?, ?, ARRAY['vegetables']::text[], ARRAY[]::bigint[],
                        TRUE, now(), now() + interval '7 days', 'direct insert',
                        decode(repeat('00', 32), 'hex'), now(), now())
                """, user.id(), agentId, perOrder, weekly, askAbove);
    }
}
