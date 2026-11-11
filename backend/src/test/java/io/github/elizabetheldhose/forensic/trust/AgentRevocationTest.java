package io.github.elizabetheldhose.forensic.trust;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class AgentRevocationTest extends TrustTestSupport {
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

    @Test
    void revokedAgentsMandatesStopApproving() throws Exception {
        assertDecision(decide(agent, attemptFor(mandateId, snapshot(agent))), "APPROVED", null);
        Attempt prepared = attemptFor(mandateId, snapshot(agent));

        JsonNode revoked = userPost(user, "/api/trust/agents/" + agent.id() + "/revoke", 200);

        assertThat(revoked.get("status").asText()).isEqualTo("REVOKED");
        assertThat(revoked.get("revokedAt").isNull()).isFalse();
        HttpResponse<String> after = submit(agent, "key-after-revoke", prepared);
        assertThat(after.statusCode()).isEqualTo(401);
        assertDecision(objectMapper.readTree(after.body()), "REJECTED", "SIGNATURE");
        assertThat(snapshotRaw(agent, nonce(), nowSeconds()).statusCode()).isEqualTo(401);
        assertThat(userGet(user, "/api/trust/mandates").get(0).get("status").asText()).isEqualTo("REVOKED");
        // The approved payment had not started (the executor is off in tests), so revoking the agent
        // cancelled it and returned its budget. Started payments are covered by PaymentCancellationTest.
        assertThat(spent(mandateId)).isZero();
        assertThat(jdbc.queryForObject("SELECT execution_state FROM payment_attempt WHERE state = 'APPROVED'",
                String.class)).isEqualTo("CANCELLED");
    }

    @Test
    void waitingAttemptOfARevokedAgentCannotBeApproved() throws Exception {
        productOf("beans", 10_000, "vegetables", "Verified Market", true);
        jdbc.update("DELETE FROM cart_item");
        addItem(user.token(), "beans", 1);
        JsonNode pending = decide(agent, attemptFor(mandateId, snapshot(agent)));
        assertDecision(pending, "NEEDS_USER", "NEW_SELLER");

        userPost(user, "/api/trust/agents/" + agent.id() + "/revoke", 200);
        JsonNode approval = userPost(user, "/api/trust/attempts/" + pending.get("attemptId").asText() + "/approve", 200);

        assertDecision(approval, "REJECTED", "MANDATE");
        assertThat(spent(mandateId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_outbox", Long.class)).isZero();
    }

    @Test
    void anAgentKeyRevokedWhileAnAttemptWaitsMakesApproveRefuseEvenIfTheMandateIsStillActive() throws Exception {
        productOf("beans", 10_000, "vegetables", "Verified Market", true);
        jdbc.update("DELETE FROM cart_item");
        addItem(user.token(), "beans", 1);
        JsonNode pending = decide(agent, attemptFor(mandateId, snapshot(agent)));
        assertDecision(pending, "NEEDS_USER", "NEW_SELLER");
        // Revoke only the KEY (not through the endpoint, which also revokes the mandate), so the re-check on
        // approve has to look at the agent's own status.
        jdbc.update("UPDATE agent_key SET status = 'REVOKED', revoked_at = now() WHERE agent_id = ?::uuid",
                agent.id().toString());
        assertThat(jdbc.queryForObject("SELECT status FROM mandate WHERE id = ?::uuid", String.class, mandateId))
                .isEqualTo("ACTIVE");

        String attemptId = pending.get("attemptId").asText();
        JsonNode refused = userPost(user, "/api/trust/attempts/" + attemptId + "/approve", 200);

        assertDecision(refused, "REJECTED", "MANDATE");
        assertThat(refused.get("reason").asText()).contains("agent");
        assertThat(spent(mandateId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_outbox", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry WHERE type = 'ATTEMPT_APPROVAL_REFUSED'",
                Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry WHERE type = 'ATTEMPT_USER_APPROVED'",
                Long.class)).isZero();
    }

    @Test
    void revokeIsLedgeredWithEveryMandateItRevoked() throws Exception {
        userPost(user, "/api/trust/agents/" + agent.id() + "/revoke", 200);

        assertThat(jdbc.queryForList("SELECT type FROM ledger_entry ORDER BY seq", String.class)).containsExactly(
                "AGENT_REGISTERED", "MANDATE_CREATED", "AGENT_REVOKED", "MANDATE_REVOKED");
        assertThat(jdbc.queryForObject("SELECT payload_json FROM ledger_entry WHERE type = 'AGENT_REVOKED'",
                String.class)).contains("\"revokedMandateIds\":[\"" + mandateId + "\"]");
        assertThat(userGet(user, "/api/trust/ledger/verify").get("valid").asBoolean()).isTrue();
    }

    @Test
    void revokedAgentCannotGetNewLimits() throws Exception {
        userPost(user, "/api/trust/agents/" + agent.id() + "/revoke", 200);
        String body = mandateBody(agent, 100_000, 100_000, 100_000, List.of("vegetables"), List.of(), true, 7, null);
        String hash = json(mockMvc.perform(post("/api/trust/mandates/preview").cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn()).get("consentHash").asText();

        MvcResult create = mockMvc.perform(post("/api/trust/mandates").cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON).content(mandateBody(agent, 100_000, 100_000, 100_000,
                        List.of("vegetables"), List.of(), true, 7, hash))).andReturn();

        assertThat(create.getResponse().getStatus()).isEqualTo(409);
        assertThat(create.getResponse().getContentAsString()).contains("agent_inactive");
    }

    @Test
    void onlyTheOwnerCanRevokeOnceAndOnlyFromAnAllowedOrigin() throws Exception {
        User stranger = newUser();
        userPost(stranger, "/api/trust/agents/" + agent.id() + "/revoke", 404);
        HttpResponse<String> noOrigin = http.send(agentRequest("/api/trust/agents/" + agent.id() + "/revoke")
                .header("Cookie", COOKIE + "=" + user.token())
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(noOrigin.statusCode()).isEqualTo(403);

        userPost(user, "/api/trust/agents/" + agent.id() + "/revoke", 200);
        JsonNode again = userPost(user, "/api/trust/agents/" + agent.id() + "/revoke", 409);
        assertThat(again.get("code").asText()).isEqualTo("agent_not_active");
        assertThat(userGet(user, "/api/trust/agents").get(0).get("status").asText()).isEqualTo("REVOKED");
    }
}
