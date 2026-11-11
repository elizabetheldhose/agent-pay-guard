package io.github.elizabetheldhose.forensic.trust.agent;

import io.github.elizabetheldhose.forensic.trust.TrustProblem;
import io.github.elizabetheldhose.forensic.trust.crypto.Ed25519;
import io.github.elizabetheldhose.forensic.trust.crypto.Hashing;
import io.github.elizabetheldhose.forensic.trust.ledger.LedgerService;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Agents and their Ed25519 public keys. The server never receives a private key: an agent
 * proves itself only by signing requests.
 */
@Service
public class AgentService {
    private final NamedParameterJdbcTemplate jdbc;
    private final LedgerService ledger;
    private final Clock clock;

    public AgentService(NamedParameterJdbcTemplate jdbc, LedgerService ledger, Clock clock) {
        this.jdbc = jdbc;
        this.ledger = ledger;
        this.clock = clock;
    }

    public record Agent(UUID agentId, long userId, String name, byte[] publicKey, String status, Instant createdAt,
                        Instant revokedAt, boolean managed) {
        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    private static final RowMapper<Agent> AGENT = (rs, n) -> new Agent(rs.getObject("agent_id", UUID.class),
            rs.getLong("user_id"), rs.getString("name"), rs.getBytes("public_key"), rs.getString("status"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant(),
            Optional.ofNullable(rs.getObject("revoked_at", OffsetDateTime.class)).map(OffsetDateTime::toInstant)
                    .orElse(null), rs.getBoolean("managed"));

    private static final String COLUMNS = "agent_id, user_id, name, public_key, status, created_at, revoked_at, managed";

    /**
     * Marks one of the user's ACTIVE agents REVOKED (row lock until commit).
     *
     * @return the revoked agent, or empty if the user has no ACTIVE agent with this id
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Agent> markRevoked(UUID agentId, long userId, Instant now) {
        return jdbc.query("""
                        UPDATE agent_key SET status = 'REVOKED', revoked_at = :now
                        WHERE agent_id = :id AND user_id = :userId AND status = 'ACTIVE'
                        RETURNING\s""" + COLUMNS,
                new MapSqlParameterSource("id", agentId).addValue("userId", userId)
                        .addValue("now", now.atOffset(ZoneOffset.UTC)), AGENT).stream().findFirst();
    }

    @Transactional
    public Agent register(long userId, String rawName, String publicKeyBase64) {
        return register(userId, rawName, publicKeyBase64, false);
    }

    /** {@code managed}: the server holds this agent's key (the Limely Assistant). */
    @Transactional
    public Agent register(long userId, String rawName, String publicKeyBase64, boolean managed) {
        String name = rawName == null ? "" : rawName.strip();
        if (name.isEmpty() || name.length() > 60) {
            throw TrustProblem.badRequest("name must be 1 to 60 characters.");
        }
        if (name.chars().anyMatch(Character::isISOControl)) {
            throw TrustProblem.badRequest("name must not contain control characters.");
        }
        byte[] key = Ed25519.parsePublicKey(publicKeyBase64).orElseThrow(() -> TrustProblem.badRequest(
                "publicKey must be a base64 Ed25519 public key (X.509 SubjectPublicKeyInfo DER, 44 bytes)."));
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Optional<Agent> created = jdbc.query("""
                        INSERT INTO agent_key (user_id, name, public_key, status, created_at, managed)
                        VALUES (:userId, :name, :key, 'ACTIVE', :now, :managed)
                        ON CONFLICT (public_key) DO NOTHING
                        RETURNING\s""" + COLUMNS,
                new MapSqlParameterSource("userId", userId).addValue("name", name).addValue("key", key)
                        .addValue("managed", managed).addValue("now", now.atOffset(ZoneOffset.UTC)), AGENT).stream().findFirst();
        Agent agent = created.orElseThrow(() -> TrustProblem.conflict("agent_key_exists",
                "This public key is already registered. Generate a new key pair for a new agent."));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("agentId", agent.agentId().toString());
        payload.put("name", agent.name());
        payload.put("publicKeySha256", Hashing.hex(Hashing.sha256(key)));
        if (managed) {
            payload.put("managed", true);
        }
        ledger.append(userId, "AGENT_REGISTERED", payload);
        return agent;
    }

    @Transactional(readOnly = true)
    public List<Agent> list(long userId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM agent_key WHERE user_id = :userId ORDER BY created_at, agent_id",
                new MapSqlParameterSource("userId", userId), AGENT);
    }

    public Optional<Agent> find(UUID agentId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM agent_key WHERE agent_id = :id",
                new MapSqlParameterSource("id", agentId), AGENT).stream().findFirst();
    }

    /** Locks the agent row until commit (serialises mandate creation per agent). */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Agent> lock(UUID agentId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM agent_key WHERE agent_id = :id FOR UPDATE",
                new MapSqlParameterSource("id", agentId), AGENT).stream().findFirst();
    }
}
