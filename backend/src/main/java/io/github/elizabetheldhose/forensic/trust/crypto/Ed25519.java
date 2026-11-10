package io.github.elizabetheldhose.forensic.trust.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;

/**
 * Ed25519 with the JDK's built-in provider. Public keys travel as base64 X.509
 * SubjectPublicKeyInfo DER (44 bytes); signatures as base64url without padding (64 bytes).
 */
public final class Ed25519 {
    public static final int SPKI_LENGTH = 44;
    private static final int SIGNATURE_LENGTH = 64;

    private Ed25519() {
    }

    /**
     * Decodes and validates a public key. Returns the canonical DER bytes, or empty if the input
     * is not a well-formed Ed25519 SPKI key.
     */
    public static Optional<byte[]> parsePublicKey(String base64) {
        if (base64 == null || base64.length() > 128) {
            return Optional.empty();
        }
        byte[] der;
        try {
            der = Base64.getDecoder().decode(base64.trim());
        } catch (IllegalArgumentException malformed) {
            return Optional.empty();
        }
        if (der.length != SPKI_LENGTH) {
            return Optional.empty();
        }
        try {
            PublicKey key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(der));
            byte[] encoded = key.getEncoded();
            return Arrays.equals(encoded, der) ? Optional.of(encoded) : Optional.empty();
        } catch (GeneralSecurityException invalid) {
            return Optional.empty();
        }
    }

    /** True only if {@code signatureB64Url} is a valid Ed25519 signature of {@code message}. */
    public static boolean verify(byte[] publicKeyDer, String message, String signatureB64Url) {
        if (signatureB64Url == null || signatureB64Url.length() > 128) {
            return false;
        }
        byte[] signature;
        try {
            signature = Base64.getUrlDecoder().decode(signatureB64Url.trim());
        } catch (IllegalArgumentException malformed) {
            return false;
        }
        if (signature.length != SIGNATURE_LENGTH) {
            return false;
        }
        try {
            PublicKey key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(publicKeyDer));
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(message.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(signature);
        } catch (GeneralSecurityException invalid) {
            return false;
        }
    }
}
