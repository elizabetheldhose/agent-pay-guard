package io.github.elizabetheldhose.forensic.trust;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Mandate creation, consent, revoke and expiry; IST week boundaries; NEEDS_USER approval. */
class MandateLifecycleTest extends TrustTestSupport {
    private static final Instant SUNDAY_2330_IST = Instant.parse("2026-11-15T18:00:00Z");
    private static final Instant MONDAY_0030_IST = Instant.parse("2026-11-15T19:00:00Z");

    private User user;
    private TestAgent agent;

    @BeforeEach
    void setUp() throws Exception {
        product("carrot", "Carrot", 10_000, null, 50, true);
    }

    private void signedInWithCart() throws Exception {
        user = newUser();
        agent = registerAgent(user, "Grocery helper");
        addItem(user.token(), "carrot", 1);
    }

    // ---- Consent and creation ----------------------------------------------------------------

    @Test
    void consentTextIsStoredExactlyAsPreviewedAndHashed() throws Exception {
        signedInWithCart();
        JsonNode mandate = approveMandate(user, agent, 200_000, 80_000, 50_000, List.of("vegetables"),
                List.of(limelyFreshId()), true);

        assertThat(mandate.get("consentText").asText()).isEqualTo("""
                I allow "Grocery helper" to pay from my Limely account on my behalf, in INR, within these limits:
                - At most ₹2,000.00 in total each week (Monday to Sunday, India time).
                - At most ₹800.00 per order.
                - Ask me first before any order above ₹500.00.
                - Only these categories: Vegetables.
                - Only these sellers without asking: Limely Fresh. Ask me first for any other seller.
                - Valid for 7 days from the moment I approve.
                I can revoke this at any time from Limits.""");
        String hashInDb = jdbc.queryForObject("SELECT encode(consent_hash, 'hex') FROM mandate", String.class);
        String recomputed = jdbc.queryForObject("SELECT encode(sha256(convert_to(consent_text, 'UTF8')), 'hex') FROM mandate",
                String.class);
        assertThat(hashInDb).isEqualTo(recomputed).isEqualTo(mandate.get("consentHash").asText());
        assertThat(mandate.get("thisWeek").get("remainingPaise").asLong()).isEqualTo(200_000);
    }

    @Test
    void approvingWithAHashOfDifferentTermsIsRefused() throws Exception {
        signedInWithCart();
        MvcResult preview = mockMvc.perform(post("/api/trust/mandates/preview").cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON).content(mandateBody(agent, 100_000, 50_000, 50_000,
                        List.of("vegetables"), List.of(), true, 7, null))).andReturn();
        String hash = json(preview).get("consentHash").asText();

        MvcResult create = mockMvc.perform(post("/api/trust/mandates").cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON).content(mandateBody(agent, 900_000, 50_000, 50_000,
                        List.of("vegetables"), List.of(), true, 7, hash))).andReturn();

        assertThat(create.getResponse().getStatus()).isEqualTo(409);
        assertThat(create.getResponse().getContentAsString()).contains("consent_changed");
    }

    @Test
    void invalidLimitsAndOtherUsersAgentsAreRefused() throws Exception {
        signedInWithCart();
        User stranger = newUser();
        assertThat(mockMvc.perform(post("/api/trust/mandates/preview").cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON).content(mandateBody(agent, 10_000, 50_000, 0,
                        List.of("vegetables"), List.of(), true, 7, null))).andReturn().getResponse().getStatus())
                .as("per-order above weekly").isEqualTo(400);
        assertThat(mockMvc.perform(post("/api/trust/mandates/preview").cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON).content(mandateBody(agent, 10_000, 5_000, 0,
                        List.of("vegetables"), List.of(), true, 14, null))).andReturn().getResponse().getStatus())
                .as("validity other than 7 or 30").isEqualTo(400);
        assertThat(mockMvc.perform(post("/api/trust/mandates/preview").cookie(cookie(stranger.token()))
                .contentType(MediaType.APPLICATION_JSON).content(mandateBody(agent, 10_000, 5_000, 0,
                        List.of("vegetables"), List.of(), true, 7, null))).andReturn().getResponse().getStatus())
                .as("someone else's agent").isEqualTo(404);
    }

    @Test
    void oneLiveMandatePerAgent() throws Exception {
        signedInWithCart();
        simpleMandate(user, agent, 100_000);
        MvcResult preview = mockMvc.perform(post("/api/trust/mandates/preview").cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON).content(mandateBody(agent, 100_000, 100_000, 100_000,
                        List.of("vegetables"), List.of(limelyFreshId()), true, 7, null))).andReturn();
        MvcResult second = mockMvc.perform(post("/api/trust/mandates").cookie(cookie(user.token()))
                .contentType(MediaType.APPLICATION_JSON).content(mandateBody(agent, 100_000, 100_000, 100_000,
                        List.of("vegetables"), List.of(limelyFreshId()), true, 7,
                        json(preview).get("consentHash").asText()))).andReturn();

        assertThat(second.getResponse().getStatus()).isEqualTo(409);
        assertThat(second.getResponse().getContentAsString()).contains("mandate_exists");
    }

    // ---- Revoke and expiry -------------------------------------------------------------------

    @Test
    void revokedMandateRejects() throws Exception {
        signedInWithCart();
        String mandateId = simpleMandate(user, agent, 100_000);
        Attempt attempt = attemptFor(mandateId, snapshot(agent));

        JsonNode revoked = userPost(user, "/api/trust/mandates/" + mandateId + "/revoke", 200);
        assertThat(revoked.get("status").asText()).isEqualTo("REVOKED");
        userPost(user, "/api/trust/mandates/" + mandateId + "/revoke", 409);

        assertDecision(decide(agent, attempt), "REJECTED", "MANDATE");
        assertThat(spent(mandateId)).isZero();
    }

    @Test
    void expiredMandateRejects() throws Exception {
        clock.set(Instant.parse("2026-11-10T06:00:00Z"));
        signedInWithCart();
        String mandateId = simpleMandate(user, agent, 100_000);
        Snapshot snapshot = snapshot(agent);

        clock.set(Instant.parse("2026-11-17T06:00:01Z")); // 7 days and 1 second later
        assertDecision(decide(agent, attemptFor(mandateId, snapshot)), "REJECTED", "MANDATE");
        assertThat(userGet(user, "/api/trust/mandates").get(0).get("status").asText()).isEqualTo("EXPIRED");
    }

    @Test
    void anotherUsersMandateIsNeverUsable() throws Exception {
        signedInWithCart();
        String mandateId = simpleMandate(user, agent, 100_000);
        User stranger = newUser();

        userPost(stranger, "/api/trust/mandates/" + mandateId + "/revoke", 404);
        assertThat(userGet(stranger, "/api/trust/mandates").size()).isZero();
    }

    // ---- IST week boundary -------------------------------------------------------------------

    @Test
    void sunday2330AndMonday0030IstFallInDifferentWeeks() throws Exception {
        clock.set(SUNDAY_2330_IST.minus(Duration.ofHours(1)));
        signedInWithCart();
        String mandateId = simpleMandate(user, agent, ONE_ITEM_TOTAL);

        clock.set(SUNDAY_2330_IST);
        assertDecision(decide(agent, attemptFor(mandateId, snapshot(agent))), "APPROVED", null);
        assertDecision(decide(agent, attemptFor(mandateId, snapshot(agent))), "REJECTED", "WEEKLY_LIMIT");

        clock.set(MONDAY_0030_IST);
        JsonNode monday = decide(agent, attemptFor(mandateId, snapshot(agent)));

        assertDecision(monday, "APPROVED", null);
        List<LocalDate> periods = jdbc.queryForList(
                "SELECT period_start FROM mandate_period ORDER BY period_start", LocalDate.class);
        assertThat(periods).containsExactly(LocalDate.parse("2026-11-09"), LocalDate.parse("2026-11-16"));
        assertThat(jdbc.queryForList("SELECT spent_paise FROM mandate_period ORDER BY period_start", Long.class))
                .containsExactly(ONE_ITEM_TOTAL, ONE_ITEM_TOTAL);
    }

    // ---- NEEDS_USER approval -----------------------------------------------------------------

    private String newSellerCart() {
        productOf("beans", 10_000, "vegetables", "GreenCart Traders");
        jdbc.update("DELETE FROM cart_item");
        return "beans";
    }

    @Test
    void userApprovalReservesAndIsLedgered() throws Exception {
        signedInWithCart();
        String mandateId = simpleMandate(user, agent, 100_000);
        addItem(user.token(), newSellerCart(), 1);
        JsonNode pending = decide(agent, attemptFor(mandateId, snapshot(agent)));
        assertDecision(pending, "NEEDS_USER", "NEW_SELLER");
        JsonNode list = userGet(user, "/api/trust/attempts?state=NEEDS_USER");
        assertThat(list.size()).isEqualTo(1);
        assertThat(list.get(0).get("lines").get(0).get("productSlug").asText()).isEqualTo("beans");

        String attemptId = pending.get("attemptId").asText();
        JsonNode approved = userPost(user, "/api/trust/attempts/" + attemptId + "/approve", 200);

        assertDecision(approved, "APPROVED", null);
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
        userPost(user, "/api/trust/attempts/" + attemptId + "/approve", 409);
        userPost(user, "/api/trust/attempts/" + attemptId + "/decline", 409);
        assertThat(userGet(user, "/api/trust/attempts").size()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry WHERE type = 'ATTEMPT_USER_APPROVED'",
                Long.class)).isEqualTo(1);
    }

    @Test
    void userApprovalRechecksTheWeeklyLimit() throws Exception {
        signedInWithCart();
        String mandateId = simpleMandate(user, agent, ONE_ITEM_TOTAL);
        Snapshot fromTrustedSeller = snapshot(agent);
        addItem(user.token(), newSellerCart(), 1);
        JsonNode pending = decide(agent, attemptFor(mandateId, snapshot(agent)));
        assertDecision(pending, "NEEDS_USER", "NEW_SELLER");
        // While it waits, the agent spends the whole week's budget elsewhere.
        assertDecision(decide(agent, attemptFor(mandateId, fromTrustedSeller)), "APPROVED", null);

        JsonNode approved = userPost(user, "/api/trust/attempts/" + pending.get("attemptId").asText() + "/approve", 200);

        assertDecision(approved, "REJECTED", "WEEKLY_LIMIT");
        assertThat(spent(mandateId)).isEqualTo(ONE_ITEM_TOTAL);
    }

    @Test
    void userApprovalRechecksTheMandate() throws Exception {
        signedInWithCart();
        String mandateId = simpleMandate(user, agent, 100_000);
        addItem(user.token(), newSellerCart(), 1);
        JsonNode pending = decide(agent, attemptFor(mandateId, snapshot(agent)));
        userPost(user, "/api/trust/mandates/" + mandateId + "/revoke", 200);

        JsonNode approved = userPost(user, "/api/trust/attempts/" + pending.get("attemptId").asText() + "/approve", 200);

        assertDecision(approved, "REJECTED", "MANDATE");
    }

    @Test
    void userCanDecline() throws Exception {
        signedInWithCart();
        String mandateId = simpleMandate(user, agent, 100_000);
        addItem(user.token(), newSellerCart(), 1);
        String attemptId = decide(agent, attemptFor(mandateId, snapshot(agent))).get("attemptId").asText();
        User stranger = newUser();
        userPost(stranger, "/api/trust/attempts/" + attemptId + "/approve", 404);

        JsonNode declined = userPost(user, "/api/trust/attempts/" + attemptId + "/decline", 200);

        assertDecision(declined, "REJECTED", "USER_DECLINED");
        assertThat(spent(mandateId)).isZero();
    }
}
