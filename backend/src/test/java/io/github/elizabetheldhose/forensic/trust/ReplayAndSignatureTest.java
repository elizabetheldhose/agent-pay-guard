package io.github.elizabetheldhose.forensic.trust;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/** Replay protection, body tampering, and the Origin exemption of the agent endpoints. */
class ReplayAndSignatureTest extends TrustTestSupport {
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
    void replayedNonceIsRejectedEvenWithANewIdempotencyKey() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent));
        assertDecision(decide(agent, attempt), "APPROVED", null);

        JsonNode replay = decide(agent, attempt);

        assertDecision(replay, "REJECTED", "NONCE_REUSED");
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
    }

    @Test
    void replayedNonceOnAnotherSnapshotIsStillRejected() throws Exception {
        Attempt first = attemptFor(mandateId, snapshot(agent));
        assertDecision(decide(agent, first), "APPROVED", null);
        Attempt second = attemptFor(mandateId, snapshot(agent)).withNonce(first.nonce());

        assertDecision(decide(agent, second), "REJECTED", "NONCE_REUSED");
    }

    @Test
    void modifiedBodyFailsTheSignatureCheck() throws Exception {
        Attempt signed = attemptFor(mandateId, snapshot(agent));
        String signature = agent.sign(signed.canonical());

        HttpResponse<String> response = submitSigned(agent, "key-tamper-1", signed.withAmount(1).json(), signature);

        assertThat(response.statusCode()).isEqualTo(401);
        assertDecision(objectMapper.readTree(response.body()), "REJECTED", "SIGNATURE");
        assertThat(attemptCount()).isZero();
        // The untouched request still goes through: the nonce was not burnt by the forgery.
        assertDecision(objectMapper.readTree(submitSigned(agent, "key-tamper-2", signed.json(), signature).body()),
                "APPROVED", null);
    }

    @Test
    void missingOrMalformedSignatureIsRejected() throws Exception {
        Attempt attempt = attemptFor(mandateId, snapshot(agent));

        assertThat(submitSigned(agent, "key-nosig-1", attempt.json(), "").statusCode()).isEqualTo(401);
        assertThat(submitSigned(agent, "key-nosig-2", attempt.json(), "not-base64!").statusCode()).isEqualTo(401);
        HttpResponse<String> noHeaders = http.send(agentRequest("/api/trust/attempts")
                .header("Idempotency-Key", "key-nosig-3")
                .POST(HttpRequest.BodyPublishers.ofString(attempt.json())).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(noHeaders.statusCode()).isEqualTo(401);
    }

    @Test
    void snapshotRequestsAreSignedAndReplayProtectedToo() throws Exception {
        String nonce = nonce();
        assertThat(snapshotRaw(agent, nonce, nowSeconds()).statusCode()).isEqualTo(201);

        HttpResponse<String> replay = snapshotRaw(agent, nonce, nowSeconds());
        assertThat(replay.statusCode()).isEqualTo(401);
        assertThat(replay.body()).contains("NONCE_REUSED");
        assertThat(snapshotRaw(agent, nonce(), nowSeconds() - 200).body()).contains("STALE_TIMESTAMP");

        HttpResponse<String> forged = http.send(agentRequest("/api/trust/cart-snapshots")
                .header("X-Agent-Id", agent.id().toString())
                .header("X-Signature", agent.sign("something else"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"nonce\":\"" + nonce() + "\",\"timestamp\":"
                        + nowSeconds() + "}")).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(forged.statusCode()).isEqualTo(401);
    }

    @Test
    void agentEndpointsNeedNoOriginButUserEndpointsStillDo() throws Exception {
        // snapshot() and decide() above already run without any Origin header.
        Attempt attempt = attemptFor(mandateId, snapshot(agent));
        assertDecision(decide(agent, attempt), "APPROVED", null);

        HttpResponse<String> approveWithoutOrigin = http.send(agentRequest(
                        "/api/trust/attempts/00000000-0000-0000-0000-000000000000/approve")
                .header("Cookie", COOKIE + "=" + user.token())
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(approveWithoutOrigin.statusCode()).isEqualTo(403);
        HttpResponse<String> mandateWithoutOrigin = http.send(agentRequest("/api/trust/mandates")
                .header("Cookie", COOKIE + "=" + user.token())
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(mandateWithoutOrigin.statusCode()).isEqualTo(403);
    }
}
