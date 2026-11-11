package io.github.elizabetheldhose.forensic.support;

import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcBuilderCustomizer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Test beans every full application context needs: an {@code OtpSender} (production has none,
 * on purpose) and a default allowed {@code Origin} on MockMvc requests so the Origin check passes.
 * A test can still override Origin per request; missing-Origin cases use real HTTP.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestAuthConfig {
    public static final String ALLOWED_ORIGIN = "http://localhost:3000";
    public static final String OTP_SECRET = "test-otp-secret-0123456789-abcdefghijklmnop";

    @Bean
    public CapturingOtpSender capturingOtpSender() {
        return new CapturingOtpSender();
    }

    /** Follows system time unless a test pins it; reset before every test. */
    @Bean
    @Primary
    public MutableClock mutableClock() {
        return new MutableClock();
    }

    /** Lets a test kill the executor after the processor answered and before the result is saved. */
    @Bean
    @Primary
    public TestCrashHook testCrashHook() {
        return new TestCrashHook();
    }

    @Bean
    public MockMvcBuilderCustomizer defaultOrigin() {
        return builder -> builder.defaultRequest(MockMvcRequestBuilders.get("/").header("Origin", ALLOWED_ORIGIN));
    }
}
