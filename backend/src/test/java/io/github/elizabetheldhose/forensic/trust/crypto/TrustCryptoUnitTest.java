package io.github.elizabetheldhose.forensic.trust.crypto;

import org.junit.jupiter.api.Test;

import java.security.KeyPairGenerator;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TrustCryptoUnitTest {

    @Test
    void rupeesUseIndianGrouping() {
        assertThat(Rupees.format(0)).isEqualTo("₹0.00");
        assertThat(Rupees.format(5)).isEqualTo("₹0.05");
        assertThat(Rupees.format(80_000)).isEqualTo("₹800.00");
        assertThat(Rupees.format(200_000)).isEqualTo("₹2,000.00");
        assertThat(Rupees.format(10_000_000)).isEqualTo("₹1,00,000.00");
        assertThat(Rupees.format(1_234_567_891)).isEqualTo("₹1,23,45,678.91");
    }

    @Test
    void canonicalJsonSortsKeysAndRefusesFloats() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("z", List.of(1, "two", true));
        value.put("a", null);
        value.put("m", Map.of("y", 2L, "b", "quote\"line\n"));
        assertThat(CanonicalJson.write(value))
                .isEqualTo("{\"a\":null,\"m\":{\"b\":\"quote\\\"line\\n\",\"y\":2},\"z\":[1,\"two\",true]}");
        assertThatThrownBy(() -> CanonicalJson.write(Map.of("x", 1.5))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void istWeeksStartMondayMidnightInKolkata() {
        assertThat(IstWeek.periodStart(Instant.parse("2026-11-15T18:29:59Z"))).isEqualTo(LocalDate.parse("2026-11-09"));
        assertThat(IstWeek.periodStart(Instant.parse("2026-11-15T18:30:00Z"))).isEqualTo(LocalDate.parse("2026-11-16"));
        assertThat(IstWeek.periodStart(Instant.parse("2026-11-16T12:00:00Z"))).isEqualTo(LocalDate.parse("2026-11-16"));
    }

    @Test
    void ed25519AcceptsOnlyWellFormedKeysAndValidSignatures() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String publicKey = Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());
        byte[] der = Ed25519.parsePublicKey(publicKey).orElseThrow();
        var signer = java.security.Signature.getInstance("Ed25519");
        signer.initSign(keys.getPrivate());
        signer.update("hello".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());

        assertThat(Ed25519.verify(der, "hello", signature)).isTrue();
        assertThat(Ed25519.verify(der, "hello!", signature)).isFalse();
        assertThat(Ed25519.verify(der, "hello", "AAAA")).isFalse();
        assertThat(Ed25519.parsePublicKey("not a key")).isEmpty();
        var rsa = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        assertThat(Ed25519.parsePublicKey(Base64.getEncoder().encodeToString(rsa.getPublic().getEncoded()))).isEmpty();
    }
}
