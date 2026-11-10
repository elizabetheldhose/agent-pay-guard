package io.github.elizabetheldhose.forensic.auth;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.support.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Sign-in, session rotation, logout, profile, and one cart across devices. */
class SignInIntegrationTest extends IntegrationTestSupport {
    private static final String PHONE = "+919845122107";

    @BeforeEach
    void catalog() {
        product("tomato", "Tomato", 3000, null, 50, true);
        product("onion", "Onion", 4000, null, 50, true);
    }

    @Test
    void firstSignInCreatesTheUserAndLaterOnesDoNot() throws Exception {
        JsonNode first = json(signIn(PHONE, null));
        assertThat(first.get("isNewUser").asBoolean()).isTrue();
        assertThat(first.get("user").get("phoneMasked").asText()).isEqualTo("+91•••••22107");
        assertThat(first.get("user").get("name").isNull()).isTrue();
        assertThat(first.get("cartMerge").get("merged").asBoolean()).isFalse();
        assertThat(first.toString()).doesNotContain("9845122107");

        JsonNode second = json(signIn(PHONE, null));
        assertThat(second.get("isNewUser").asBoolean()).isFalse();
        assertThat(second.get("user").get("id").asLong()).isEqualTo(first.get("user").get("id").asLong());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM app_user", Long.class)).isEqualTo(1);
    }

    @Test
    void signInRotatesTheSessionAndTheOldGuestCookieStopsWorking() throws Exception {
        String guest = startSession("tomato", 2);
        MvcResult result = signIn(PHONE, guest);
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        assertThat(setCookie).contains("HttpOnly").contains("SameSite=Lax").contains("Path=/");
        String signedIn = tokenFrom(setCookie);
        assertThat(signedIn).isNotEqualTo(guest);

        // Old guest token: unknown session, so the cart endpoint clears the cookie and shows nothing.
        MvcResult stale = mockMvc.perform(get("/api/cart").cookie(cookie(guest))).andReturn();
        assertThat(stale.getResponse().getHeader("Set-Cookie")).contains("Max-Age=0");
        assertThat(json(stale).get("lines")).isEmpty();
        assertThat(mockMvc.perform(get("/api/me").cookie(cookie(guest))).andReturn().getResponse().getStatus())
                .isEqualTo(401);

        // New token: signed in, and the guest's cart came along.
        JsonNode cart = getCart(signedIn);
        assertThat(cart.get("lines")).hasSize(1);
        assertThat(cart.get("lines").get(0).get("quantity").asInt()).isEqualTo(2);
        assertThat(sessionCount()).isEqualTo(1);
    }

    @Test
    void signingInOnAnotherDeviceKeepsTheFirstDeviceSignedIn() throws Exception {
        String deviceA = signInToken(PHONE, null);
        String deviceB = signInToken(PHONE, null);
        assertThat(deviceA).isNotEqualTo(deviceB);
        assertMe(deviceA, 200);
        assertMe(deviceB, 200);
    }

    @Test
    void twoSignedInSessionsShareOneCart() throws Exception {
        String deviceA = signInToken(PHONE, null);
        String deviceB = signInToken(PHONE, null);

        addItem(deviceA, "tomato", 2);
        JsonNode seenByB = getCart(deviceB);
        assertThat(seenByB.get("lines")).hasSize(1);
        assertThat(seenByB.get("itemCount").asInt()).isEqualTo(2);

        // B changes it with optimistic locking; A sees the result and the new version.
        mockMvc.perform(patch("/api/cart/items/tomato").cookie(cookie(deviceB))
                .contentType(MediaType.APPLICATION_JSON).content(setBody(5, seenByB.get("version").asLong())));
        addItem(deviceB, "onion", 1);
        JsonNode seenByA = getCart(deviceA);
        assertThat(seenByA.get("itemCount").asInt()).isEqualTo(6);
        assertThat(seenByA.get("version").asLong()).isEqualTo(getCart(deviceB).get("version").asLong());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cart", Long.class)).isEqualTo(1);
    }

    @Test
    void logoutEndsOnlyThisSessionAndKeepsTheCart() throws Exception {
        String deviceA = signInToken(PHONE, null);
        String deviceB = signInToken(PHONE, null);
        addItem(deviceA, "tomato", 3);

        MvcResult logout = mockMvc.perform(post("/api/auth/logout").cookie(cookie(deviceA))).andReturn();
        assertThat(logout.getResponse().getStatus()).isEqualTo(204);
        assertThat(logout.getResponse().getHeader("Set-Cookie")).contains("limely_sid=").contains("Max-Age=0");

        assertMe(deviceA, 401);
        assertThat(getCart(deviceA).get("lines")).isEmpty();
        assertMe(deviceB, 200);
        assertThat(getCart(deviceB).get("itemCount").asInt()).isEqualTo(3);

        // Signing in again finds the same cart.
        assertThat(getCart(signInToken(PHONE, null)).get("itemCount").asInt()).isEqualTo(3);
    }

    @Test
    void logoutWithoutASessionStillAnswers204() throws Exception {
        assertThat(mockMvc.perform(post("/api/auth/logout")).andReturn().getResponse().getStatus()).isEqualTo(204);
    }

    @Test
    void meRequiresSignIn() throws Exception {
        assertThat(mockMvc.perform(get("/api/me")).andReturn().getResponse().getStatus()).isEqualTo(401);
        String guest = startSession("tomato");
        MvcResult asGuest = mockMvc.perform(get("/api/me").cookie(cookie(guest))).andReturn();
        assertThat(asGuest.getResponse().getStatus()).isEqualTo(401);
        assertThat(asGuest.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(mockMvc.perform(patch("/api/me").cookie(cookie(guest)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"X\"}")).andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void profileAndAddressCanBeSaved() throws Exception {
        String token = signInToken(PHONE, null);

        MvcResult updated = mockMvc.perform(patch("/api/me").cookie(cookie(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"  Priya Nair \",\"email\":\"priya@example.com\"}")).andReturn();
        assertThat(updated.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(updated).get("name").asText()).isEqualTo("Priya Nair");

        MvcResult address = mockMvc.perform(post("/api/me/addresses").cookie(cookie(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"label\":\"HOME\",\"line1\":\"12, 4th Cross, Indiranagar\",\"city\":\"Bengaluru\","
                        + "\"pincode\":\"560038\"}")).andReturn();
        assertThat(address.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(address).get("label").asText()).isEqualTo("HOME");

        JsonNode me = json(mockMvc.perform(get("/api/me").cookie(cookie(token))).andReturn());
        assertThat(me.get("email").asText()).isEqualTo("priya@example.com");
        assertThat(me.get("addresses")).hasSize(1);
        assertThat(me.get("addresses").get(0).get("pincode").asText()).isEqualTo("560038");

        // Blank email clears it.
        MvcResult cleared = mockMvc.perform(patch("/api/me").cookie(cookie(token))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Priya\",\"email\":\"\"}")).andReturn();
        assertThat(json(cleared).get("email").isNull()).isTrue();
    }

    @Test
    void profileValidation() throws Exception {
        String token = signInToken(PHONE, null);
        assertBadRequest(patch("/api/me"), token, "{\"name\":\"   \"}", "Enter your name.");
        assertBadRequest(patch("/api/me"), token, "{\"name\":\"Priya\",\"email\":\"not-an-email\"}",
                "Enter a valid email address.");
        assertBadRequest(post("/api/me/addresses"), token,
                "{\"label\":\"HOME\",\"line1\":\"12 Main\",\"city\":\"Bengaluru\",\"pincode\":\"060038\"}",
                "Enter a 6-digit pincode.");
        assertBadRequest(post("/api/me/addresses"), token,
                "{\"label\":\"PALACE\",\"line1\":\"12 Main\",\"city\":\"Bengaluru\",\"pincode\":\"560038\"}",
                "Request body is missing or is not valid JSON.");
    }

    private void assertMe(String token, int status) throws Exception {
        assertThat(mockMvc.perform(get("/api/me").cookie(cookie(token))).andReturn().getResponse().getStatus())
                .isEqualTo(status);
    }

    private void assertBadRequest(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder,
                                  String token, String body, String detail) throws Exception {
        MvcResult result = mockMvc.perform(builder.cookie(cookie(token)).contentType(MediaType.APPLICATION_JSON)
                .content(body)).andReturn();
        assertThat(result.getResponse().getStatus()).as(body).isEqualTo(400);
        assertThat(json(result).get("detail").asText()).isEqualTo(detail);
    }
}
