package io.github.elizabetheldhose.forensic.trust.attempt;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Payment attempts. See {@code MandateRepository} for the trust lock order. */
@Repository
public class AttemptRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public AttemptRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record AttemptRow(UUID id, String idempotencyKey, long userId, UUID agentId, UUID mandateId,
                             UUID snapshotId, long amountPaise, byte[] payloadHash, String state,
                             String failedCheck, String reason, Instant createdAt, Instant decidedAt) {}

    public record PendingRow(UUID id, UUID mandateId, UUID snapshotId, String agentName, long amountPaise,
                             String state, String failedCheck, String reason, Instant createdAt) {}

    /** An attempt the housekeeping job just expired. */
    public record ExpiredRow(UUID id, long userId, UUID mandateId, UUID snapshotId, long amountPaise,
                             byte[] payloadHash) {}

    private static final String COLUMNS = """
            id, idempotency_key, user_id, agent_id, mandate_id, snapshot_id, amount_paise, payload_hash,
            state, failed_check, reason, created_at, decided_at""";

    private static final RowMapper<AttemptRow> ATTEMPT = (rs, n) -> new AttemptRow(rs.getObject("id", UUID.class),
            rs.getString("idempotency_key"), rs.getLong("user_id"), rs.getObject("agent_id", UUID.class),
            rs.getObject("mandate_id", UUID.class), rs.getObject("snapshot_id", UUID.class),
            rs.getLong("amount_paise"), rs.getBytes("payload_hash"), rs.getString("state"),
            rs.getString("failed_check"), rs.getString("reason"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant(),
            Optional.ofNullable(rs.getObject("decided_at", OffsetDateTime.class)).map(OffsetDateTime::toInstant)
                    .orElse(null));

    public Optional<AttemptRow> findByKey(String idempotencyKey) {
        return jdbc.query("SELECT " + COLUMNS + " FROM payment_attempt WHERE idempotency_key = :key",
                new MapSqlParameterSource("key", idempotencyKey), ATTEMPT).stream().findFirst();
    }

    /**
     * Inserts the attempt as RECEIVED. If another request with the same key is in flight this
     * waits on the unique index until it commits, then returns empty.
     */
    public Optional<UUID> insertReceived(String idempotencyKey, long userId, UUID agentId, UUID mandateId,
                                         long amountPaise, byte[] payloadHash, Instant now) {
        return jdbc.queryForList("""
                        INSERT INTO payment_attempt (idempotency_key, user_id, agent_id, mandate_id, amount_paise,
                                                     payload_hash, state, created_at, payer)
                        VALUES (:key, :userId, :agentId, :mandateId, :amount, :payloadHash, 'RECEIVED', :now, 'AGENT')
                        ON CONFLICT (idempotency_key) DO NOTHING
                        RETURNING id
                        """,
                new MapSqlParameterSource("key", idempotencyKey).addValue("userId", userId)
                        .addValue("agentId", agentId).addValue("mandateId", mandateId)
                        .addValue("amount", amountPaise).addValue("payloadHash", payloadHash)
                        .addValue("now", utc(now)), UUID.class).stream().findFirst();
    }

    /**
     * A person's own checkout: stored directly as APPROVED (there is no gate decision to make), with no agent and no
     * mandate. If another request with the same key is in flight this waits on the unique index until it commits,
     * then returns empty.
     */
    public Optional<UUID> insertUserApproved(String idempotencyKey, long userId, UUID snapshotId, long amountPaise,
                                             byte[] payloadHash, Instant now) {
        return jdbc.queryForList("""
                        INSERT INTO payment_attempt (idempotency_key, user_id, agent_id, mandate_id, snapshot_id,
                                                     amount_paise, payload_hash, state, created_at, decided_at, payer)
                        VALUES (:key, :userId, NULL, NULL, :snapshotId, :amount, :payloadHash, 'APPROVED', :now, :now,
                                'USER')
                        ON CONFLICT (idempotency_key) DO NOTHING
                        RETURNING id
                        """,
                new MapSqlParameterSource("key", idempotencyKey).addValue("userId", userId)
                        .addValue("snapshotId", snapshotId).addValue("amount", amountPaise)
                        .addValue("payloadHash", payloadHash).addValue("now", utc(now)), UUID.class)
                .stream().findFirst();
    }

    public void decide(UUID id, String state, String failedCheck, String reason, UUID snapshotId, Instant now) {
        jdbc.update("""
                        UPDATE payment_attempt
                        SET state = :state, failed_check = :failedCheck, reason = :reason,
                            snapshot_id = :snapshotId, decided_at = :now
                        WHERE id = :id
                        """,
                new MapSqlParameterSource("id", id).addValue("state", state).addValue("failedCheck", failedCheck)
                        .addValue("reason", reason).addValue("snapshotId", snapshotId).addValue("now", utc(now)));
    }

    /** Locks one of the user's attempts until commit. */
    public Optional<AttemptRow> lockForUser(UUID id, long userId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM payment_attempt WHERE id = :id AND user_id = :userId FOR UPDATE",
                new MapSqlParameterSource("id", id).addValue("userId", userId), ATTEMPT).stream().findFirst();
    }

    /**
     * Attempts waiting for the user, plus those that expired unanswered since {@code expiredSince}
     * (so the user can see what they missed).
     */
    public List<PendingRow> pendingForUser(long userId, Instant expiredSince) {
        return jdbc.query("""
                        SELECT pa.id, pa.mandate_id, pa.snapshot_id, a.name AS agent_name, pa.amount_paise,
                               pa.state, pa.failed_check, pa.reason, pa.created_at
                        FROM payment_attempt pa JOIN agent_key a ON a.agent_id = pa.agent_id
                        WHERE pa.user_id = :userId
                          AND (pa.state = 'NEEDS_USER' OR (pa.state = 'EXPIRED' AND pa.decided_at >= :since))
                        ORDER BY pa.created_at, pa.id
                        """,
                new MapSqlParameterSource("userId", userId).addValue("since", utc(expiredSince)),
                (rs, n) -> new PendingRow(rs.getObject("id", UUID.class), rs.getObject("mandate_id", UUID.class),
                        rs.getObject("snapshot_id", UUID.class), rs.getString("agent_name"),
                        rs.getLong("amount_paise"), rs.getString("state"), rs.getString("failed_check"),
                        rs.getString("reason"), rs.getObject("created_at", OffsetDateTime.class).toInstant()));
    }

    /** Ids of NEEDS_USER attempts created at or before {@code cutoff}, oldest first. */
    public List<UUID> dueForExpiry(Instant cutoff, int limit) {
        return jdbc.queryForList("""
                        SELECT id FROM payment_attempt
                        WHERE state = 'NEEDS_USER' AND created_at <= :cutoff
                        ORDER BY created_at, id LIMIT :limit
                        """,
                new MapSqlParameterSource("cutoff", utc(cutoff)).addValue("limit", limit), UUID.class);
    }

    /**
     * Expires one attempt if it is still NEEDS_USER and old enough. Waits for (and then respects)
     * a user decision in progress on the same row.
     */
    public java.util.Optional<ExpiredRow> expire(UUID id, Instant cutoff, Instant now, String reason) {
        return jdbc.query("""
                        UPDATE payment_attempt
                        SET state = 'EXPIRED', failed_check = 'EXPIRED', reason = :reason, decided_at = :now
                        WHERE id = :id AND state = 'NEEDS_USER' AND created_at <= :cutoff
                        RETURNING id, user_id, mandate_id, snapshot_id, amount_paise, payload_hash
                        """,
                new MapSqlParameterSource("id", id).addValue("cutoff", utc(cutoff)).addValue("now", utc(now))
                        .addValue("reason", reason),
                (rs, n) -> new ExpiredRow(rs.getObject("id", UUID.class), rs.getLong("user_id"),
                        rs.getObject("mandate_id", UUID.class), rs.getObject("snapshot_id", UUID.class),
                        rs.getLong("amount_paise"), rs.getBytes("payload_hash"))).stream().findFirst();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
