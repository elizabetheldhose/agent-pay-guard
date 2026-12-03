package io.github.elizabetheldhose.forensic.auth.otp;

import io.github.elizabetheldhose.forensic.auth.config.AuthProperties;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Code generation and keyed hashing. Everything stored in Redis passes through
 * HMAC-SHA256 keyed by the server secret:
 * <ul>
 *   <li>key names use {@code HMAC(secret, phone)} (and {@code HMAC(secret, "ip:" + ip)}), so a
 *       Redis dump cannot be matched against the ~6 billion possible Indian mobile numbers
 *       without the secret;</li>
 *   <li>the stored code is {@code HMAC(secret, phone + ":" + code)}, binding it to the phone.</li>
 * </ul>
 */
@Component
@org.springframework.context.annotation.Profile("!demo")
public class OtpCrypto {
    private static final String ALGORITHM = "HmacSHA256";
    private static final HexFormat HEX = HexFormat.of();

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public OtpCrypto(AuthProperties properties) {
        this.key = new SecretKeySpec(properties.otpSecret().getBytes(StandardCharsets.UTF_8), ALGORITHM);
    }

    /** Six digits, uniformly from 000000-999999 (leading zeros kept). */
    public String newCode() {
        return String.format("%06d", random.nextInt(1_000_000));
    }

    public String phoneKey(String phone) {
        return HEX.formatHex(hmac(phone));
    }

    public String ipKey(String ip) {
        return HEX.formatHex(hmac("ip:" + ip));
    }

    public String codeMac(String phone, String code) {
        return HEX.formatHex(hmac(phone + ":" + code));
    }

    /** Constant-time comparison of two hex MACs. */
    public static boolean macEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                actual.getBytes(StandardCharsets.US_ASCII));
    }

    private byte[] hmac(String message) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException("HmacSHA256 is unavailable", impossible);
        }
    }
}
