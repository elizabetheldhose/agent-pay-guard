package io.github.elizabetheldhose.forensic.trust;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The signed v2 snapshot request narrows a snapshot to the lines it names. The v1 request (no lines) is unchanged:
 * it freezes the whole cart. The lines are covered by the signature, in both directions.
 */
class SnapshotSubsetTest extends TrustTestSupport {
    private TestAgent agent;
    private User user;

    private void setUp() throws Exception {
        productOf("carrot", 10_000, "vegetables", "Limely Fresh");
        productOf("onion", 4_000, "vegetables", "Limely Fresh");
        user = newUser();
        agent = registerAgent(user, "custom");
        addItem(user.token(), "carrot", 2);
        addItem(user.token(), "onion", 1);
    }

    private HttpResponse<String> post(String body, String signed) throws Exception {
        return http.send(agentRequest("/api/trust/cart-snapshots")
                .header("X-Agent-Id", agent.id().toString())
                .header("X-Signature", agent.sign(signed))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private String v2(String nonce, long ts, String... lines) {
        StringBuilder out = new StringBuilder("limely-snapshot-request-v2\nnonce=" + nonce + "\ntimestamp=" + ts);
        for (String line : lines) {
            out.append("\nline=").append(line);
        }
        return out.toString();
    }

    private static String body(String nonce, long ts, String linesJson) {
        return "{\"nonce\":\"" + nonce + "\",\"timestamp\":" + ts
                + (linesJson == null ? "" : ",\"lines\":" + linesJson) + "}";
    }

    @Test
    void aRequestWithoutLinesStillFreezesTheWholeCart() throws Exception {
        setUp();
        HttpResponse<String> response = snapshotRaw(agent, nonce(), nowSeconds());

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode lines = objectMapper.readTree(response.body()).get("lines");
        assertThat(lines).hasSize(2);
    }

    @Test
    void aV2RequestFreezesOnlyTheNamedQuantitiesAndPricesThemAlone() throws Exception {
        setUp();
        String nonce = nonce();
        long ts = nowSeconds();
        // Signed with the lines in slug order; the body may list them in any order.
        HttpResponse<String> response = post(body(nonce, ts,
                "[{\"slug\":\"onion\",\"quantity\":1},{\"slug\":\"carrot\",\"quantity\":1}]"),
                v2(nonce, ts, "carrot|1", "onion|1"));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        JsonNode snapshot = objectMapper.readTree(response.body());
        assertThat(snapshot.get("lines")).hasSize(2);
        assertThat(snapshot.get("lines").get(0).get("quantity").asInt()).as("1 of the 2 carrots").isEqualTo(1);
        assertThat(snapshot.get("itemTotalPaise").asLong()).isEqualTo(14_000);
        assertThat(jdbc.queryForObject("SELECT sum(quantity) FROM cart_snapshot_line", Long.class)).isEqualTo(2);
    }

    @Test
    void aSubsetSnapshotIsPayableAndOnlyItsQuantitiesLeaveTheCart() throws Exception {
        setUp();
        String mandate = approveMandate(user, agent, 1_000_000, 1_000_000, 1_000_000, java.util.List.of("vegetables"),
                java.util.List.of(limelyFreshId()), true).get("id").asText();
        String nonce = nonce();
        long ts = nowSeconds();
        JsonNode snapshotJson = objectMapper.readTree(post(body(nonce, ts, "[{\"slug\":\"carrot\",\"quantity\":1}]"),
                v2(nonce, ts, "carrot|1")).body());
        Snapshot snapshot = new Snapshot(snapshotJson.get("snapshotId").asText(),
                snapshotJson.get("snapshotHash").asText(), snapshotJson.get("totalPaise").asLong());

        JsonNode decision = decide(agent, attemptFor(mandate, snapshot));
        assertDecision(decision, "APPROVED", null);
        settlePayments();

        assertThat(cartQty(user, "carrot")).as("one of two carrots was paid").isEqualTo(1);
        assertThat(cartQty(user, "onion")).as("the onion was not part of this payment").isEqualTo(1);
    }

    @Test
    void moreThanTheCartHoldsOrAProductNotInTheCartIsRefused() throws Exception {
        setUp();
        String nonce = nonce();
        long ts = nowSeconds();
        assertThat(post(body(nonce, ts, "[{\"slug\":\"carrot\",\"quantity\":3}]"), v2(nonce, ts, "carrot|3"))
                .statusCode()).isEqualTo(422);
        String second = nonce();
        assertThat(post(body(second, ts, "[{\"slug\":\"mango\",\"quantity\":1}]"), v2(second, ts, "mango|1"))
                .statusCode()).isEqualTo(422);
    }

    @Test
    void malformedLinesAreARefusedBeforeAnySignatureWork() throws Exception {
        setUp();
        for (String lines : new String[]{"[]", "[{\"slug\":\"carrot\",\"quantity\":0}]",
                "[{\"slug\":\"carrot\",\"quantity\":1},{\"slug\":\"carrot\",\"quantity\":1}]",
                "[{\"slug\":\"car|rot\",\"quantity\":1}]", "[{\"quantity\":1}]"}) {
            String nonce = nonce();
            long ts = nowSeconds();
            assertThat(post(body(nonce, ts, lines), v2(nonce, ts, "carrot|1")).statusCode()).as(lines).isEqualTo(400);
        }
    }

    @Test
    void theLinesAreCoveredByTheSignature() throws Exception {
        setUp();
        long ts = nowSeconds();

        // A v1 signature cannot carry lines.
        String a = nonce();
        assertThat(post(body(a, ts, "[{\"slug\":\"carrot\",\"quantity\":1}]"),
                "limely-snapshot-request-v1\nnonce=" + a + "\ntimestamp=" + ts).statusCode()).isEqualTo(401);
        // A v2 signature over one set of lines does not verify another.
        String b = nonce();
        assertThat(post(body(b, ts, "[{\"slug\":\"carrot\",\"quantity\":2}]"), v2(b, ts, "carrot|1")).statusCode())
                .isEqualTo(401);
        // A v2 signature cannot be used for a request without lines.
        String c = nonce();
        assertThat(post(body(c, ts, null), v2(c, ts, "carrot|1")).statusCode()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart_snapshot", Long.class)).isZero();
    }
}
