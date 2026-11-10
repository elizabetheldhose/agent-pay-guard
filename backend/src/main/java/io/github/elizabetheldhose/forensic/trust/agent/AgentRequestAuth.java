package io.github.elizabetheldhose.forensic.trust.agent;

import io.github.elizabetheldhose.forensic.trust.agent.AgentService.Agent;
import io.github.elizabetheldhose.forensic.trust.crypto.Ed25519;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Authenticates agent requests: Ed25519 signature by an ACTIVE agent key, a timestamp within
 * {@link #MAX_SKEW} of server time, and a nonce the agent has never used before.
 */
@Component
public class AgentRequestAuth {
    public static final Duration MAX_SKEW = Duration.ofMinutes(2);
    public static final Pattern NONCE = Pattern.compile("^[A-Za-z0-9_-]{16,64}$");

    private final AgentService agents;
    private final NamedParameterJdbcTemplate jdbc;

    public AgentRequestAuth(AgentService agents, NamedParameterJdbcTemplate jdbc) {
        this.agents = agents;
        this.jdbc = jdbc;
    }

    public static Optional<UUID> parseAgentId(String header) {
        if (header == null || header.length() != 36) {
            return Optional.empty();
        }
        try {
            UUID id = UUID.fromString(header);
            return id.toString().equals(header) ? Optional.of(id) : Optional.empty();
        } catch (IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }

    /** The ACTIVE agent whose key signed {@code canonical}, or empty. Does not reveal which part failed. */
    public Optional<Agent> verify(String agentIdHeader, String canonical, String signature) {
        return parseAgentId(agentIdHeader)
                .flatMap(agents::find)
                .filter(Agent::active)
                .filter(agent -> Ed25519.verify(agent.publicKey(), canonical, signature));
    }

    public static boolean fresh(long timestampSeconds, Instant now) {
        long skew = Math.abs(now.getEpochSecond() - timestampSeconds);
        return skew <= MAX_SKEW.toSeconds();
    }

    /**
     * Records the nonce for this agent. A second request with the same nonce waits on the unique
     * index until the first commits, then sees the conflict.
     *
     * @return false if this agent has already used the nonce
     */
    /**
     * Deletes nonces first seen before {@code cutoff}.
     *
     * <p>Safe as long as {@code cutoff} is at least {@code 2 x MAX_SKEW} in the past. A nonce first
     * used at time S was signed with a timestamp T where |S - T| <= 2 min. A replay at time R
     * passes the timestamp check only if |R - T| <= 2 min, so R <= S + 4 min. After that the replay
     * fails as STALE_TIMESTAMP, and remembering the nonce no longer matters.</p>
     */
    @Transactional
    public int purgeNoncesSeenBefore(Instant cutoff) {
        return jdbc.update("DELETE FROM used_nonce WHERE seen_at < :cutoff",
                new MapSqlParameterSource("cutoff", cutoff.atOffset(ZoneOffset.UTC)));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean consumeNonce(UUID agentId, String nonce, Instant now) {
        return jdbc.update("""
                        INSERT INTO used_nonce (agent_id, nonce, seen_at) VALUES (:agentId, :nonce, :now)
                        ON CONFLICT (agent_id, nonce) DO NOTHING
                        """,
                new MapSqlParameterSource("agentId", agentId).addValue("nonce", nonce)
                        .addValue("now", now.atOffset(ZoneOffset.UTC))) == 1;
    }
}
