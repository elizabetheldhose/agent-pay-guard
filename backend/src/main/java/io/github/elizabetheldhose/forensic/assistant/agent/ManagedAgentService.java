package io.github.elizabetheldhose.forensic.assistant.agent;

import io.github.elizabetheldhose.forensic.trust.agent.AgentService;
import io.github.elizabetheldhose.forensic.trust.agent.AgentService.Agent;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;

/** "Turn on Limely Assistant": one server-held Ed25519 key pair per user, registered like any agent. */
@Service
public class ManagedAgentService {
    public static final String NAME = "Limely Assistant";

    private final AgentService agents;
    private final AgentKeyCipher cipher;
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    public ManagedAgentService(AgentService agents, AgentKeyCipher cipher, NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.agents = agents;
        this.cipher = cipher;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Optional<Agent> findActive(long userId) {
        return agents.list(userId).stream().filter(a -> a.managed() && a.active()).findFirst();
    }

    /** Idempotent: returns the user's live managed agent, creating it (key pair, encrypted key) if needed. */
    @Transactional
    public Agent enable(long userId) {
        // Serialise concurrent enables for one user on the user row.
        jdbc.queryForObject("SELECT id FROM app_user WHERE id = :id FOR UPDATE",
                new MapSqlParameterSource("id", userId), Long.class);
        Optional<Agent> existing = findActive(userId);
        if (existing.isPresent()) {
            return existing.get();
        }
        KeyPair pair;
        try {
            pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        Agent agent = agents.register(userId, NAME,
                Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()), true);
        byte[] pkcs8 = pair.getPrivate().getEncoded();
        try {
            AgentKeyCipher.Sealed sealed = cipher.seal(pkcs8, ManagedAgentSigner.aad(agent.agentId()));
            jdbc.update("""
                            INSERT INTO agent_private_key (agent_id, key_version, iv, ciphertext, created_at)
                            VALUES (:id, :version, :iv, :ct, :now)
                            """,
                    new MapSqlParameterSource("id", agent.agentId()).addValue("version", AgentKeyCipher.KEY_VERSION)
                            .addValue("iv", sealed.iv()).addValue("ct", sealed.ciphertext())
                            .addValue("now", clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC)));
        } finally {
            Arrays.fill(pkcs8, (byte) 0);
        }
        return agent;
    }
}
