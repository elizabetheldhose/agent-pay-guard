package io.github.elizabetheldhose.forensic.assistant.agent;

import io.github.elizabetheldhose.forensic.assistant.AssistantProperties;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-256-GCM for the managed agent's private key. The key comes from the environment
 * (production: a KMS). The application refuses to start when the assistant is enabled and the
 * key is missing or is not 32 bytes of base64. The agent id is bound in as additional
 * authenticated data, so a ciphertext cannot be moved to another agent row.
 */
@Component
public class AgentKeyCipher {
    public static final short KEY_VERSION = 1;
    private static final int IV_BYTES = 12;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public AgentKeyCipher(AssistantProperties properties) {
        if (!properties.enabled()) {
            this.key = null;
            return;
        }
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(properties.agentKeyEncryptionKey().trim());
        } catch (IllegalArgumentException malformed) {
            throw new IllegalStateException("LIMELY_AGENT_KEY_ENCRYPTION_KEY must be base64 of 32 bytes "
                    + "(for example: openssl rand -base64 32). The assistant is enabled, so it is required.");
        }
        if (raw.length != 32) {
            throw new IllegalStateException("LIMELY_AGENT_KEY_ENCRYPTION_KEY must decode to exactly 32 bytes. "
                    + "The assistant is enabled, so it is required.");
        }
        this.key = new SecretKeySpec(raw, "AES");
    }

    public record Sealed(byte[] iv, byte[] ciphertext) {}

    public Sealed seal(byte[] plaintext, byte[] aad) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, requireKey(), new GCMParameterSpec(128, iv));
            cipher.updateAAD(aad);
            return new Sealed(iv, cipher.doFinal(plaintext));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not encrypt the agent key", e);
        }
    }

    public byte[] open(byte[] iv, byte[] ciphertext, byte[] aad) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, requireKey(), new GCMParameterSpec(128, iv));
            cipher.updateAAD(aad);
            return cipher.doFinal(ciphertext);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not decrypt the agent key", e);
        }
    }

    private SecretKeySpec requireKey() {
        if (key == null) {
            throw new IllegalStateException("The assistant is not enabled");
        }
        return key;
    }
}
