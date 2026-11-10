package io.github.elizabetheldhose.forensic.auth.otp;

import io.github.elizabetheldhose.forensic.auth.config.AuthProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.redis.RedisConnectionFailureException;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** "OTP store unavailable" logs say what failed, without leaking secrets, phones or keys. */
@ExtendWith(OutputCaptureExtension.class)
class OtpStoreFailureLoggingTest {
    private static final String OTP_SECRET = "otp-secret-value-that-must-not-leak-0123";
    private static final String REDIS_PASSWORD = "redis-pa55word-must-not-leak";
    private static final String PHONE = "+919845122107";
    private static final String HEX_KEY = "ab".repeat(32);

    private final AuthProperties properties = new AuthProperties(OTP_SECRET, Duration.ofMinutes(5), 5,
            Duration.ofMinutes(15), Duration.ofSeconds(30), Duration.ofHours(1), 5, 20);
    private final OtpStore store = mock(OtpStore.class);
    private final OtpService service = new OtpService(store, new OtpCrypto(properties), (phone, code) -> { },
            properties, REDIS_PASSWORD);

    private static RedisConnectionFailureException failure() {
        IllegalStateException cause = new IllegalStateException(
                "WRONGPASS for redis://default:" + REDIS_PASSWORD + "@localhost:6379\n key otp:code:" + HEX_KEY
                        + " secret=" + OTP_SECRET);
        return new RedisConnectionFailureException("Unable to connect to Redis", cause);
    }

    @Test
    void requestFailureLogsTheExceptionClassAndMessage(CapturedOutput output) {
        when(store.recordRequest(anyString(), anyString(), anyString(), any(), any(), any(), anyInt(), anyInt()))
                .thenThrow(failure());

        assertThatThrownBy(() -> service.request(PHONE, "203.0.113.7")).isInstanceOf(OtpUnavailableException.class);

        String line = output.getAll().lines().filter(l -> l.contains("OTP store unavailable")).findFirst().orElseThrow();
        assertThat(line).contains("refusing sign-in request: RedisConnectionFailureException: Unable to connect to Redis")
                .contains("(cause: IllegalStateException: WRONGPASS for redis://default:[redacted]@localhost:6379")
                .contains("otp:code:[hex]");
        assertLeaksNothing(output.getAll());
    }

    @Test
    void verifyFailureLogsTheExceptionClassAndMessage(CapturedOutput output) {
        when(store.check(anyString(), anyInt(), any())).thenThrow(failure());

        assertThatThrownBy(() -> service.verify(PHONE, "123456")).isInstanceOf(OtpUnavailableException.class);

        assertThat(output.getAll()).contains(
                "OTP store unavailable; refusing verification: RedisConnectionFailureException: Unable to connect to Redis");
        assertLeaksNothing(output.getAll());
    }

    @Test
    void descriptionsAreOneLineAndBounded() {
        String long_ = "x".repeat(1000);
        String described = service.describe(new RedisConnectionFailureException("line1\nline2 " + long_));
        assertThat(described).doesNotContain("\n").startsWith("RedisConnectionFailureException: line1 line2");
        assertThat(described.length()).isLessThanOrEqualTo(301);
        assertThat(service.describe(new RedisConnectionFailureException(null)))
                .isEqualTo("RedisConnectionFailureException");
    }

    private static void assertLeaksNothing(String output) {
        assertThat(output).doesNotContain(REDIS_PASSWORD).doesNotContain(OTP_SECRET).doesNotContain(HEX_KEY)
                .doesNotContain("9845122107").doesNotContain("123456");
    }
}
