package io.github.elizabetheldhose.forensic.auth;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.elizabetheldhose.forensic.support.IntegrationTestSupport;
import io.github.elizabetheldhose.forensic.support.TestAuthConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** OTP rules: storage, expiry, attempts, lockout, single use, rate limits, enumeration, logging. */
class OtpIntegrationTest extends IntegrationTestSupport {
    private static final String PHONE = "+919845122107";
    private static final String OTHER_PHONE = "+917012345678";

    @Test
    void storesOnlyKeyedHashesInRedis() throws Exception {
        assertThat(requestOtp(PHONE).getResponse().getStatus()).isEqualTo(202);
        String code = otpSender.lastCode(PHONE).orElseThrow();
        assertThat(code).matches("[0-9]{6}");

        String phoneKey = hmacHex(PHONE);
        Set<String> keys = redis.keys("*");
        assertThat(keys).contains("otp:code:" + phoneKey, "otp:cooldown:" + phoneKey, "otp:sends:" + phoneKey);
        String plainSha = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(PHONE.getBytes(StandardCharsets.UTF_8)));
        for (String key : keys) {
            assertThat(key).doesNotContain("9845122107").doesNotContain(plainSha);
        }

        Map<Object, Object> stored = redis.opsForHash().entries("otp:code:" + phoneKey);
        assertThat(stored).containsOnlyKeys("mac", "attempts");
        assertThat(stored.get("mac")).isEqualTo(hmacHex(PHONE + ":" + code)).isNotEqualTo(code);
        // The plain code appears in no key and no string or hash value.
        for (String key : keys) {
            String type = redis.type(key).code();
            if ("string".equals(type)) {
                assertThat(redis.opsForValue().get(key)).isNotEqualTo(code);
            } else if ("hash".equals(type)) {
                assertThat(redis.opsForHash().values(key)).doesNotContain(code);
            }
        }
    }

    @Test
    void codeExpiresAfterFiveMinutes() throws Exception {
        requestOtp(PHONE);
        String key = "otp:code:" + hmacHex(PHONE);
        assertThat(redis.getExpire(key)).isBetween(290L, 300L);

        // Simulate the five minutes passing.
        redis.expire(key, java.time.Duration.ofMillis(1));
        Thread.sleep(50);
        MvcResult result = verifyOtp(PHONE, otpSender.lastCode(PHONE).orElseThrow(), null);
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(result).has("attemptsRemaining")).isFalse();
    }

    @Test
    void fiveWrongAttemptsDeleteTheCodeAndLockThePhone() throws Exception {
        requestOtp(PHONE);
        String code = otpSender.lastCode(PHONE).orElseThrow();
        String wrong = code.equals("000000") ? "111111" : "000000";

        for (int remaining = 4; remaining >= 1; remaining--) {
            MvcResult result = verifyOtp(PHONE, wrong, null);
            assertThat(result.getResponse().getStatus()).isEqualTo(400);
            assertThat(json(result).get("attemptsRemaining").asInt()).isEqualTo(remaining);
        }
        MvcResult fifth = verifyOtp(PHONE, wrong, null);
        assertLimited(fifth, "otp_locked");
        assertThat(Long.parseLong(fifth.getResponse().getHeader("Retry-After"))).isBetween(890L, 900L);
        assertThat(redis.hasKey("otp:code:" + hmacHex(PHONE))).isFalse();
        assertThat(redis.getExpire("otp:lock:" + hmacHex(PHONE))).isBetween(890L, 900L);

        // Locked: even the right code fails, and no new code can be requested.
        assertLimited(verifyOtp(PHONE, code, null), "otp_locked");
        assertLimited(requestOtp(PHONE), "otp_locked");
        assertThat(otpSender.sendCount()).isEqualTo(1);
    }

    @Test
    void aCodeWorksOnlyOnce() throws Exception {
        requestOtp(PHONE);
        String code = otpSender.lastCode(PHONE).orElseThrow();
        assertThat(verifyOtp(PHONE, code, null).getResponse().getStatus()).isEqualTo(200);
        MvcResult again = verifyOtp(PHONE, code, null);
        assertThat(again.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(again).get("detail").asText()).contains("didn't work");
    }

    @Test
    void aCodeIsBoundToItsPhone() throws Exception {
        requestOtp(PHONE);
        requestOtp(OTHER_PHONE);
        String codeForPhone = otpSender.lastCode(PHONE).orElseThrow();
        String codeForOther = otpSender.lastCode(OTHER_PHONE).orElseThrow();
        if (!codeForPhone.equals(codeForOther)) {
            assertThat(verifyOtp(OTHER_PHONE, codeForPhone, null).getResponse().getStatus()).isEqualTo(400);
        }
        assertThat(verifyOtp(OTHER_PHONE, codeForOther, null).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void resendWithinThirtySecondsIsRefused() throws Exception {
        MvcResult first = requestOtp(PHONE);
        assertThat(first.getResponse().getStatus()).isEqualTo(202);
        assertThat(json(first).get("retryAfterSeconds").asLong()).isEqualTo(30);

        MvcResult second = requestOtp(PHONE);
        assertLimited(second, "otp_cooldown");
        assertThat(Long.parseLong(second.getResponse().getHeader("Retry-After"))).isBetween(1L, 30L);
        assertThat(otpSender.sendCount()).isEqualTo(1);
    }

    @Test
    void atMostFiveSendsPerPhonePerHour() throws Exception {
        for (int i = 0; i < 5; i++) {
            assertThat(requestOtp(PHONE).getResponse().getStatus()).isEqualTo(202);
            redis.delete("otp:cooldown:" + hmacHex(PHONE));
        }
        MvcResult sixth = requestOtp(PHONE);
        assertLimited(sixth, "otp_rate_limited");
        assertThat(Long.parseLong(sixth.getResponse().getHeader("Retry-After"))).isBetween(3500L, 3600L);
        assertThat(otpSender.sendCount()).isEqualTo(5);
    }

    @Test
    void atMostTwentyRequestsPerIpPerHourAndOtherIpsAreUnaffected() throws Exception {
        for (int i = 0; i < 20; i++) {
            assertThat(requestFrom("203.0.113.7", phone(i)).getResponse().getStatus()).isEqualTo(202);
        }
        assertLimited(requestFrom("203.0.113.7", phone(20)), "otp_rate_limited");
        assertThat(requestFrom("198.51.100.9", phone(21)).getResponse().getStatus()).isEqualTo(202);
    }

    /**
     * The Next.js rewrite forwards a client's X-Forwarded-For untouched, so forwarded headers must
     * not influence the per-IP key. Over real HTTP (Tomcat as deployed), every request comes from
     * 127.0.0.1 and claims a different client; the limit still applies to the real peer.
     */
    @Test
    void spoofedForwardedHeadersDoNotBypassThePerIpLimit() throws Exception {
        for (int i = 0; i < 20; i++) {
            assertThat(spoofedRequest(phone(i), i).statusCode()).isEqualTo(202);
        }
        HttpResponse<String> blocked = spoofedRequest(phone(20), 20);
        assertThat(blocked.statusCode()).isEqualTo(429);
        assertThat(blocked.headers().firstValue("Retry-After")).isPresent();
        assertThat(objectMapper.readTree(blocked.body()).get("code").asText()).isEqualTo("otp_rate_limited");
        // One IP bucket in Redis: the TCP peer's.
        assertThat(redis.keys("otp:ip:*")).hasSize(1).containsExactly("otp:ip:" + hmacHex("ip:127.0.0.1"));
    }

    @Test
    void responseIsIdenticalForKnownAndUnknownPhones() throws Exception {
        jdbc.update("INSERT INTO app_user (phone_e164, name) VALUES (?, 'Priya')", PHONE);
        MvcResult known = requestOtp(PHONE);
        MvcResult unknown = requestOtp(OTHER_PHONE);

        assertThat(known.getResponse().getStatus()).isEqualTo(unknown.getResponse().getStatus()).isEqualTo(202);
        assertThat(known.getResponse().getContentAsString()).isEqualTo(unknown.getResponse().getContentAsString());
        assertThat(headers(known)).isEqualTo(headers(unknown));

        // Same for a refusal (cooldown).
        MvcResult knownAgain = requestOtp(PHONE);
        MvcResult unknownAgain = requestOtp(OTHER_PHONE);
        assertThat(knownAgain.getResponse().getStatus()).isEqualTo(unknownAgain.getResponse().getStatus()).isEqualTo(429);
        assertThat(json(knownAgain).get("code")).isEqualTo(json(unknownAgain).get("code"));
    }

    @Test
    void rejectsNumbersThatAreNotIndianMobilesInE164() throws Exception {
        for (String bad : new String[] {"9845122107", "+9198451221070", "+915845122107", "+11234567890",
                "+91 9845122107", "", "+91984512210a"}) {
            MvcResult result = requestOtp(bad);
            assertThat(result.getResponse().getStatus()).as(bad).isEqualTo(400);
            assertThat(json(result).get("detail").asText()).isEqualTo("Enter a valid Indian mobile number.");
        }
        assertThat(mockMvc.perform(post("/api/auth/otp/verify").contentType(MediaType.APPLICATION_JSON)
                .content(verifyBody(PHONE, "12345"))).andReturn().getResponse().getStatus()).isEqualTo(400);
        assertThat(otpSender.sendCount()).isZero();
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void neverLogsFullPhoneNumbersOrCodes(CapturedOutput output) throws Exception {
        requestOtp(PHONE);
        String code = otpSender.lastCode(PHONE).orElseThrow();
        verifyOtp(PHONE, code.equals("000000") ? "111111" : "000000", null);
        signIn(OTHER_PHONE, null);
        requestOtp("+91984512210");

        String all = output.getAll();
        assertThat(all).doesNotContain("9845122107").doesNotContain("7012345678");
        assertThat(all).contains("+91•••••22107");
        // Codes are random digits that could appear by chance in timestamps or ports, so check only
        // this application's log lines.
        all.lines().filter(line -> line.contains("forensic")).forEach(line ->
                assertThat(line).doesNotContain(code));
    }

    // ---- helpers ---------------------------------------------------------------------------

    private static String phone(int i) {
        return "+9190000" + String.format("%05d", i);
    }

    private MvcResult requestFrom(String ip, String phone) throws Exception {
        return mockMvc.perform(post("/api/auth/otp/request").with(request -> {
            request.setRemoteAddr(ip);
            return request;
        }).contentType(MediaType.APPLICATION_JSON).content(phoneBody(phone))).andReturn();
    }

    private HttpResponse<String> spoofedRequest(String phone, int i) throws Exception {
        String fake = "198.18.0." + (i + 1);
        HttpRequest request = request("/api/auth/otp/request", null)
                .header("X-Forwarded-For", fake + ", 10.0.0." + (i + 1))
                .header("X-Real-IP", fake)
                .header("Forwarded", "for=" + fake)
                .header("X-Forwarded-Proto", "https")
                .POST(HttpRequest.BodyPublishers.ofString(phoneBody(phone)))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void assertLimited(MvcResult result, String code) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(429);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(result.getResponse().getHeader("Retry-After")).isNotNull();
        JsonNode body = json(result);
        assertThat(body.get("code").asText()).isEqualTo(code);
        assertThat(body.get("retryAfterSeconds").asLong())
                .isEqualTo(Long.parseLong(result.getResponse().getHeader("Retry-After")));
    }

    private static Map<String, Object> headers(MvcResult result) {
        Map<String, Object> headers = new LinkedHashMap<>();
        for (String name : result.getResponse().getHeaderNames()) {
            headers.put(name, result.getResponse().getHeaders(name));
        }
        return headers;
    }

    static String hmacHex(String message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(TestAuthConfig.OTP_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
    }
}
