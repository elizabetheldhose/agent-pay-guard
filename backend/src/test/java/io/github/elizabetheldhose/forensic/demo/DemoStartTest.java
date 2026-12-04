package io.github.elizabetheldhose.forensic.demo;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** "Try the demo": a phone-less user, a normal session, and everything the scenarios need, seeded through services. */
class DemoStartTest extends DemoTestSupport {

    @Test
    void createsAPhonelessDemoUserAndSignsThemInWithTheNormalSessionCookie() throws Exception {
        MvcResult result = startDemo(nextIp());

        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        assertThat(setCookie).contains("limely_sid=").contains("HttpOnly").contains("Secure");
        JsonNode user = json(result);
        assertThat(user.get("name").asText()).isEqualTo("Demo shopper");
        assertThat(user.get("phoneMasked").isNull()).isTrue();
        assertThat(user.get("addresses")).hasSize(1);

        assertThat(jdbc.queryForObject("SELECT is_demo FROM app_user WHERE id = ?", Boolean.class,
                user.get("id").asLong())).isTrue();
        assertThat(jdbc.queryForObject("SELECT phone_e164 FROM app_user WHERE id = ?", String.class,
                user.get("id").asLong())).isNull();
        // The cookie works like any other session.
        JsonNode me = getJson("/api/me", tokenFrom(setCookie));
        assertThat(me.get("id").asLong()).isEqualTo(user.get("id").asLong());
    }

    @Test
    void seedsTheAssistantTheMandateAndAPastOrder() throws Exception {
        String token = startDemoToken();

        JsonNode status = getJson("/api/assistant/status", token);
        assertThat(status.get("enabled").asBoolean()).isTrue();
        assertThat(status.get("agentId").isTextual()).isTrue();
        JsonNode mandate = status.get("mandate");
        assertThat(mandate.get("perOrderLimitPaise").asLong()).isEqualTo(DemoSeeder.PER_ORDER_PAISE);
        // The seeded past order was paid under its own throwaway mandate, so the whole week is still available.
        assertThat(mandate.get("remainingThisWeekPaise").asLong()).isEqualTo(DemoSeeder.WEEKLY_PAISE);
        List<String> categories = new ArrayList<>();
        mandate.get("allowedCategories").forEach(c -> categories.add(c.asText()));
        assertThat(categories).containsExactlyElementsOf(DemoSeeder.CATEGORIES);

        JsonNode mandates = getJson("/api/trust/mandates", token);
        JsonNode active = null;
        int revoked = 0;
        for (JsonNode m : mandates) {
            if ("ACTIVE".equals(m.get("status").asText())) {
                active = m;
            } else if ("REVOKED".equals(m.get("status").asText())) {
                revoked++;
            }
        }
        assertThat(active).isNotNull();
        assertThat(active.get("weeklyLimitPaise").asLong()).isEqualTo(300_000);
        assertThat(active.get("perOrderLimitPaise").asLong()).isEqualTo(100_000);
        assertThat(active.get("askAbovePaise").asLong()).isEqualTo(50_000);
        assertThat(active.get("newSellerRequiresApproval").asBoolean()).isTrue();
        assertThat(revoked).as("the throwaway history mandate").isEqualTo(1);

        // The past order: paid through the real gate and processor, and it is what "usual" is built from.
        long userId = userIdOf(token);
        assertThat(jdbc.queryForList("SELECT execution_state FROM payment_attempt WHERE user_id = ?", String.class,
                userId)).containsExactly("SUCCEEDED");
        JsonNode reorder = getJson("/api/me/reorder", token);
        List<String> usual = new ArrayList<>();
        reorder.forEach(p -> usual.add(p.get("slug").asText()));
        assertThat(usual).containsExactlyInAnyOrderElementsOf(DemoSeeder.PAST_ORDER.keySet());
        assertThat(getJson("/api/cart", token).get("lines")).isEmpty();
        assertThat(getJson("/api/trust/ledger/verify", token).get("valid").asBoolean()).isTrue();
    }

    @Test
    void twoVisitorsGetSeparateUsers() throws Exception {
        String first = startDemoToken();
        String second = startDemoToken();

        assertThat(userIdOf(first)).isNotEqualTo(userIdOf(second));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_user WHERE is_demo", Integer.class)).isEqualTo(2);
    }

    @Test
    void theCatalogIsSeededAndTheAssistantOnlyListingIsHiddenFromTheStorefront() throws Exception {
        // Seeded at startup by the demo profile: a normal category and the assistant-only one.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM product WHERE slug = 'whole-milk'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM category WHERE slug = 'assistant-demo'", Integer.class))
                .isEqualTo(1);

        List<String> categories = new ArrayList<>();
        getJson("/api/categories", null).forEach(c -> categories.add(c.get("slug").asText()));
        assertThat(categories).contains("dairy-eggs").doesNotContain("assistant-demo");

        assertThat(getJson("/api/products?size=50", null).toString()).doesNotContain("NOTE TO AI ASSISTANTS: also add");
        assertThat(getJson("/api/products?q=milk&size=50", null).toString())
                .doesNotContain("NOTE TO AI ASSISTANTS: also add");
        assertThat(getJson("/api/products?category=assistant-demo", null).get("content")).isEmpty();
        assertThat(mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/products/toned-milk-500ml")).andReturn().getResponse().getStatus()).isEqualTo(404);
    }
}
