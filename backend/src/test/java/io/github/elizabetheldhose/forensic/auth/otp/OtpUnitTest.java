package io.github.elizabetheldhose.forensic.auth.otp;

import io.github.elizabetheldhose.forensic.auth.config.AuthProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class OtpUnitTest {
    private final OtpCrypto crypto = new OtpCrypto(new AuthProperties("x".repeat(32), Duration.ofMinutes(5), 5,
            Duration.ofMinutes(15), Duration.ofSeconds(30), Duration.ofHours(1), 5, 20));

    @Test
    void validatesIndianMobilesInE164() {
        assertThat(PhoneNumbers.isValid("+919845122107")).isTrue();
        assertThat(PhoneNumbers.isValid("+916000000000")).isTrue();
        assertThat(PhoneNumbers.isValid("+915845122107")).isFalse();
        assertThat(PhoneNumbers.isValid("919845122107")).isFalse();
        assertThat(PhoneNumbers.isValid("+9198451221071")).isFalse();
        assertThat(PhoneNumbers.isValid(null)).isFalse();
    }

    @Test
    void masksAllButTheLastFiveDigits() {
        assertThat(PhoneNumbers.mask("+919845122107")).isEqualTo("+91•••••22107");
        assertThat(PhoneNumbers.mask("garbage")).doesNotContain("garbage");
    }

    @Test
    void codesAreSixDigitsIncludingLeadingZeros() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 2000; i++) {
            String code = crypto.newCode();
            assertThat(code).matches("[0-9]{6}");
            seen.add(code);
        }
        assertThat(seen.size()).isGreaterThan(1990);
    }

    @Test
    void macsAreKeyedAndBoundToThePhone() {
        OtpCrypto otherSecret = new OtpCrypto(new AuthProperties("y".repeat(32), Duration.ofMinutes(5), 5,
                Duration.ofMinutes(15), Duration.ofSeconds(30), Duration.ofHours(1), 5, 20));
        assertThat(crypto.codeMac("+919845122107", "123456")).hasSize(64)
                .isNotEqualTo(crypto.codeMac("+919845122108", "123456"))
                .isNotEqualTo(otherSecret.codeMac("+919845122107", "123456"));
        assertThat(crypto.phoneKey("+919845122107")).isNotEqualTo(otherSecret.phoneKey("+919845122107"));
        assertThat(OtpCrypto.macEquals("ab", "ab")).isTrue();
        assertThat(OtpCrypto.macEquals("ab", "ac")).isFalse();
        assertThat(OtpCrypto.macEquals(null, "ab")).isFalse();
    }

    @Test
    void propertiesNeverPrintTheSecret() {
        assertThat(new AuthProperties("s3cr3t".repeat(6), Duration.ofMinutes(5), 5, Duration.ofMinutes(15),
                Duration.ofSeconds(30), Duration.ofHours(1), 5, 20).toString()).doesNotContain("s3cr3t");
    }
}
