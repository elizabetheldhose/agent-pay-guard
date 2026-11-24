package io.github.elizabetheldhose.forensic.trust;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.support.IntegrationTestSupport;
import io.github.elizabetheldhose.forensic.trust.payment.PaymentExecutor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Helpers for InstantTrust tests. Users act through MockMvc with their session cookie (the default
 * Origin is allowed); agents act through real HTTP with NO Origin header and only their
 * Ed25519 signature, exactly like the dev-agent CLI.
 */
public abstract class TrustTestSupport extends IntegrationTestSupport {
    /** Product total 10000 + delivery 3000 + handling 900 (below the free-delivery threshold). */
    protected static final long ONE_ITEM_TOTAL = 13_900;
    private static final AtomicLong PHONES = new AtomicLong(9_876_500_000L);

    @Autowired protected PaymentExecutor executor;

    protected record TestAgent(UUID id, KeyPair keys) {
        public String sign(String message) throws Exception {
            Signature signer = Signature.getInstance("Ed25519");
            signer.initSign(keys.getPrivate());
            signer.update(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
        }
    }

    /** A handle for an agent whose key the server holds (the assistant): only the id is known to the test. */
    protected static TestAgent serverHeldAgent(UUID id) {
        return new TestAgent(id, null);
    }

    protected record Snapshot(String id, String hash, long total) {}

    protected record User(String token, long id) {}

    // ---- Users, catalog, agents ------------------------------------------------------------

    protected User newUser() throws Exception {
        String phone = "+91" + PHONES.incrementAndGet();
        String token = signInToken(phone, null);
        long id = jdbc.queryForObject("SELECT id FROM app_user WHERE phone_e164 = ?", Long.class, phone);
        return new User(token, id);
    }

    protected long sellerId(String name, boolean verified) {
        return jdbc.queryForList("SELECT id FROM seller WHERE name = ?", Long.class, name).stream().findFirst()
                .orElseGet(() -> jdbc.queryForObject("INSERT INTO seller (name, verified) VALUES (?, ?) RETURNING id",
                        Long.class, name, verified));
    }

    protected long categoryId(String slug) {
        return jdbc.queryForList("SELECT id FROM category WHERE slug = ?", Long.class, slug).stream().findFirst()
                .orElseGet(() -> jdbc.queryForObject("""
                        INSERT INTO category (slug, name, sort_order)
                        VALUES (?, initcap(?), (SELECT coalesce(max(sort_order), 0) + 1 FROM category)) RETURNING id
                        """, Long.class, slug, slug));
    }

    /** A product in {@code categorySlug}, sold by {@code sellerName} (created if missing). */
    protected long productOf(String slug, int pricePaise, String categorySlug, String sellerName) {
        return productOf(slug, pricePaise, categorySlug, sellerName, "Limely Fresh".equals(sellerName));
    }

    /** Like the above, with the seller's {@code verified} flag stated (it only applies if the seller is created here). */
    protected long productOf(String slug, int pricePaise, String categorySlug, String sellerName, boolean verified) {
        long category = categoryId(categorySlug);
        long seller = sellerId(sellerName, verified);
        return jdbc.queryForObject("""
                        INSERT INTO product (slug, name, description, category_id, seller_id, unit_label,
                                             price_paise, mrp_paise, image_url, stock_qty, rating, rating_count, active)
                        VALUES (?, initcap(?), 'Fresh', ?, ?, '1 pc', ?, NULL, NULL, 50, 4.5, 10, TRUE)
                        RETURNING id
                        """, Long.class, slug, slug, category, seller, pricePaise);
    }

    protected long limelyFreshId() {
        return sellerId("Limely Fresh", true);
    }

    protected TestAgent registerAgent(User user, String name) throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String publicKey = Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());
        MvcResult result = mockMvc.perform(post("/api/trust/agents").cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\",\"publicKey\":\"" + publicKey + "\"}")).andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(201);
        return new TestAgent(UUID.fromString(json(result).get("agentId").asText()), keys);
    }

    // ---- Mandates --------------------------------------------------------------------------

    protected static String mandateBody(TestAgent agent, long weekly, long perOrder, long askAbove,
                                        List<String> categories, List<Long> sellers, boolean newSellerApproval,
                                        int days, String consentHash) {
        return "{\"agentId\":\"" + agent.id() + "\",\"weeklyLimitPaise\":" + weekly
                + ",\"perOrderLimitPaise\":" + perOrder + ",\"askAbovePaise\":" + askAbove
                + ",\"allowedCategories\":[" + String.join(",", categories.stream().map(c -> "\"" + c + "\"").toList())
                + "],\"allowedSellerIds\":" + sellers + ",\"newSellerRequiresApproval\":" + newSellerApproval
                + ",\"validityDays\":" + days
                + (consentHash == null ? "" : ",\"consentHash\":\"" + consentHash + "\"") + "}";
    }

    /** Previews and approves a mandate; returns its JSON. */
    protected JsonNode approveMandate(User user, TestAgent agent, long weekly, long perOrder, long askAbove,
                                      List<String> categories, List<Long> sellers, boolean newSellerApproval)
            throws Exception {
        MvcResult preview = mockMvc.perform(post("/api/trust/mandates/preview").cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON)
                .content(mandateBody(agent, weekly, perOrder, askAbove, categories, sellers, newSellerApproval, 7, null)))
                .andReturn();
        assertThat(preview.getResponse().getStatus()).as(preview.getResponse().getContentAsString()).isEqualTo(200);
        String hash = json(preview).get("consentHash").asText();
        MvcResult created = mockMvc.perform(post("/api/trust/mandates").cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON)
                .content(mandateBody(agent, weekly, perOrder, askAbove, categories, sellers, newSellerApproval, 7, hash)))
                .andReturn();
        assertThat(created.getResponse().getStatus()).as(created.getResponse().getContentAsString()).isEqualTo(201);
        return json(created);
    }

    /** A generous mandate: vegetables only, Limely Fresh approved, nothing asks. */
    protected String simpleMandate(User user, TestAgent agent, long weekly) throws Exception {
        return approveMandate(user, agent, weekly, weekly, weekly, List.of("vegetables"),
                List.of(limelyFreshId()), true).get("id").asText();
    }

    protected JsonNode userPost(User user, String path, int expectedStatus) throws Exception {
        MvcResult result = mockMvc.perform(post(path).cookie(cookie(user.token()))).andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString())
                .isEqualTo(expectedStatus);
        return json(result);
    }

    protected JsonNode userGet(User user, String path) throws Exception {
        MvcResult result = mockMvc.perform(get(path).cookie(cookie(user.token()))).andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return json(result);
    }

    // ---- Agent calls (real HTTP, no Origin) ------------------------------------------------

    protected static String nonce() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    protected long nowSeconds() {
        return clock.instant().getEpochSecond();
    }

    protected HttpRequest.Builder agentRequest(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
    }

    protected Snapshot snapshot(TestAgent agent) throws Exception {
        HttpResponse<String> response = snapshotRaw(agent, nonce(), nowSeconds());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        JsonNode body = objectMapper.readTree(response.body());
        return new Snapshot(body.get("snapshotId").asText(), body.get("snapshotHash").asText(),
                body.get("totalPaise").asLong());
    }

    protected HttpResponse<String> snapshotRaw(TestAgent agent, String nonce, long timestamp) throws Exception {
        String canonical = "limely-snapshot-request-v1\nnonce=" + nonce + "\ntimestamp=" + timestamp;
        return http.send(agentRequest("/api/trust/cart-snapshots")
                .header("X-Agent-Id", agent.id().toString())
                .header("X-Signature", agent.sign(canonical))
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"nonce\":\"" + nonce + "\",\"timestamp\":" + timestamp + "}")).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** The fields of a payment attempt; {@link #canonical()} is what the agent signs. */
    protected record Attempt(String mandateId, String snapshotId, String snapshotHash, long amountPaise,
                             String currency, String nonce, long timestamp) {
        public String canonical() {
            return "limely-attempt-v1\nmandateId=" + mandateId + "\nsnapshotId=" + snapshotId + "\nsnapshotHash="
                    + snapshotHash + "\namountPaise=" + amountPaise + "\ncurrency=" + currency + "\nnonce=" + nonce
                    + "\ntimestamp=" + timestamp;
        }

        public String json() {
            return "{\"mandateId\":\"" + mandateId + "\",\"snapshotId\":\"" + snapshotId + "\",\"snapshotHash\":\""
                    + snapshotHash + "\",\"amountPaise\":" + amountPaise + ",\"currency\":\"" + currency
                    + "\",\"nonce\":\"" + nonce + "\",\"timestamp\":" + timestamp + "}";
        }

        public Attempt withAmount(long amount) {
            return new Attempt(mandateId, snapshotId, snapshotHash, amount, currency, nonce, timestamp);
        }

        public Attempt withCurrency(String value) {
            return new Attempt(mandateId, snapshotId, snapshotHash, amountPaise, value, nonce, timestamp);
        }

        public Attempt withSnapshotHash(String value) {
            return new Attempt(mandateId, snapshotId, value, amountPaise, currency, nonce, timestamp);
        }

        public Attempt withTimestamp(long value) {
            return new Attempt(mandateId, snapshotId, snapshotHash, amountPaise, currency, nonce, value);
        }

        public Attempt withNonce(String value) {
            return new Attempt(mandateId, snapshotId, snapshotHash, amountPaise, currency, value, timestamp);
        }
    }

    protected Attempt attemptFor(String mandateId, Snapshot snapshot) {
        return new Attempt(mandateId, snapshot.id(), snapshot.hash(), snapshot.total(), "INR", nonce(), nowSeconds());
    }

    protected HttpResponse<String> submit(TestAgent agent, String idempotencyKey, Attempt attempt) throws Exception {
        return submitSigned(agent, idempotencyKey, attempt.json(), agent.sign(attempt.canonical()));
    }

    protected HttpResponse<String> submitSigned(TestAgent agent, String idempotencyKey, String body, String signature)
            throws Exception {
        return http.send(agentRequest("/api/trust/attempts")
                .header("Idempotency-Key", idempotencyKey)
                .header("X-Agent-Id", agent.id().toString())
                .header("X-Signature", signature)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Submits with a fresh idempotency key and expects HTTP 200; returns the decision JSON. */
    protected JsonNode decide(TestAgent agent, Attempt attempt) throws Exception {
        HttpResponse<String> response = submit(agent, "key-" + UUID.randomUUID(), attempt);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return objectMapper.readTree(response.body());
    }

    protected static void assertDecision(JsonNode decision, String state, String failedCheck) {
        assertThat(decision.get("state").asText()).as(decision.toString()).isEqualTo(state);
        if (failedCheck == null) {
            assertThat(decision.get("failedCheck").isNull()).as(decision.toString()).isTrue();
        } else {
            assertThat(decision.get("failedCheck").asText()).as(decision.toString()).isEqualTo(failedCheck);
        }
    }

    protected long spent(String mandateId) {
        return jdbc.queryForList("SELECT spent_paise FROM mandate_period WHERE mandate_id = ?::uuid", Long.class,
                mandateId).stream().mapToLong(Long::longValue).sum();
    }

    /**
     * Pays every PENDING payment through the real executor and the fake processor, so the user's earlier payment is
     * SUCCEEDED (not unresolved) before the next one is requested. Never edits a payment row.
     */
    protected void settlePayments() {
        for (int round = 0; round < 20; round++) {
            executor.pollOnce();
            if (jdbc.queryForObject("SELECT count(*) FROM payment_outbox WHERE status = 'PENDING'", Long.class) == 0) {
                return;
            }
        }
        throw new AssertionError("payments did not settle");
    }

    protected int cartQty(User who, String slug) {
        return jdbc.queryForList("""
                        SELECT ci.quantity FROM cart_item ci JOIN cart c ON c.id = ci.cart_id
                        JOIN product p ON p.id = ci.product_id WHERE c.user_id = ? AND p.slug = ?
                        """, Integer.class, who.id(), slug).stream().findFirst().orElse(0);
    }

    /** Makes sure the user's cart holds at least {@code quantity} of the product (a paid order may have cleared it). */
    protected void ensureInCart(User who, String slug, int quantity) throws Exception {
        int have = jdbc.queryForList("""
                        SELECT ci.quantity FROM cart_item ci JOIN cart c ON c.id = ci.cart_id
                        JOIN product p ON p.id = ci.product_id WHERE c.user_id = ? AND p.slug = ?
                        """, Integer.class, who.id(), slug).stream().findFirst().orElse(0);
        if (have < quantity) {
            addItem(who.token(), slug, quantity - have);
        }
    }

    protected long attemptCount() {
        return jdbc.queryForObject("SELECT count(*) FROM payment_attempt", Long.class);
    }
}
