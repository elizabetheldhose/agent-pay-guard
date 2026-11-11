package io.github.elizabetheldhose.forensic.assistant.agent;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

/**
 * The ONLY code that decrypts a managed agent's private key. It exposes one operation, sign, and
 * returns only the signature. Nothing here logs, and the key bytes are zeroed after use.
 */
@Component
public class ManagedAgentSigner {
    private final NamedParameterJdbcTemplate jdbc;
    private final AgentKeyCipher cipher;

    public ManagedAgentSigner(NamedParameterJdbcTemplate jdbc, AgentKeyCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    /** Ed25519 signature of the UTF-8 canonical string, base64url without padding. */
    public String sign(UUID agentId, String canonical) {
        var row = jdbc.query("SELECT iv, ciphertext FROM agent_private_key WHERE agent_id = :id",
                new MapSqlParameterSource("id", agentId),
                (rs, n) -> new AgentKeyCipher.Sealed(rs.getBytes("iv"), rs.getBytes("ciphertext")))
                .stream().findFirst().orElseThrow(() -> new IllegalStateException("No managed key for this agent"));
        byte[] pkcs8 = cipher.open(row.iv(), row.ciphertext(), aad(agentId));
        try {
            PrivateKey key = KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
            Signature signer = Signature.getInstance("Ed25519");
            signer.initSign(key);
            signer.update(canonical.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not sign", e);
        } finally {
            Arrays.fill(pkcs8, (byte) 0);
        }
    }

    static byte[] aad(UUID agentId) {
        return ("limely-agent-key-v1|" + agentId).getBytes(StandardCharsets.UTF_8);
    }
}
