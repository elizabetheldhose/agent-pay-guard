package io.github.elizabetheldhose.forensic.trust.mandate;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Mandates and their weekly spend rows, in plain SQL so locks are explicit.
 *
 * <p><strong>Trust lock order.</strong> Every trust transaction takes locks in this order and
 * never the other way round: {@code agent_key} (mandate creation and agent revoke) →
 * {@code mandate} (FOR SHARE in the gate, row lock on revoke) → {@code payment_attempt} +
 * {@code payment_outbox} (together, one statement: user approve/decline, the payment executor, and
 * cancelling PENDING payments on revoke) → {@code cart_snapshot} → {@code mandate_period} →
 * {@code ledger_head}. The payment executor takes no mandate lock, and the user approve path
 * reaches the mandate only for a NEEDS_USER attempt, which a revoke does not lock, so neither can
 * close a cycle. No trust path locks {@code app_user} or a cart, so the sign-in and cart lock
 * orders are unaffected.</p>
 *
 * <p>Arrays are passed as comma-joined text and split in SQL. Category slugs and seller ids are
 * validated before they get here and never contain commas.</p>
 */
@Repository
public class MandateRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public MandateRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record MandateRow(UUID id, long userId, UUID agentId, String agentName, String agentStatus,
                             String status, String currency,
                             long perOrderLimitPaise, long weeklyLimitPaise, long askAbovePaise,
                             List<String> allowedCategories, List<Long> allowedSellerIds,
                             boolean newSellerRequiresApproval, Instant validFrom, Instant validUntil,
                             String consentText, byte[] consentHash, Instant approvedAt, Instant revokedAt,
                             Instant createdAt) {

        /** ACTIVE, REVOKED or EXPIRED as of {@code now}; expiry is derived, not stored. */
        public String effectiveStatus(Instant now) {
            if ("REVOKED".equals(status) || "EXPIRED".equals(status)) {
                return status;
            }
            return now.isBefore(validUntil) ? "ACTIVE" : "EXPIRED";
        }
    }

    public record NewMandate(long userId, UUID agentId, long perOrderLimitPaise, long weeklyLimitPaise,
                             long askAbovePaise, List<String> allowedCategories, List<Long> allowedSellerIds,
                             boolean newSellerRequiresApproval, Instant validFrom, Instant validUntil,
                             String consentText, byte[] consentHash, Instant now) {}

    private static final String SELECT = """
            SELECT m.id, m.user_id, m.agent_id, a.name AS agent_name, a.status AS agent_status, m.status, m.currency,
                   m.per_order_limit_paise, m.weekly_limit_paise, m.ask_above_paise,
                   m.allowed_categories, m.allowed_seller_ids, m.new_seller_requires_approval,
                   m.valid_from, m.valid_until, m.consent_text, m.consent_hash,
                   m.approved_at, m.revoked_at, m.created_at
            FROM mandate m JOIN agent_key a ON a.agent_id = m.agent_id
            """;

    private static final RowMapper<MandateRow> MANDATE = (rs, n) -> new MandateRow(
            rs.getObject("id", UUID.class), rs.getLong("user_id"), rs.getObject("agent_id", UUID.class),
            rs.getString("agent_name"), rs.getString("agent_status"), rs.getString("status"), rs.getString("currency"),
            rs.getLong("per_order_limit_paise"), rs.getLong("weekly_limit_paise"), rs.getLong("ask_above_paise"),
            strings(rs.getArray("allowed_categories")), longs(rs.getArray("allowed_seller_ids")),
            rs.getBoolean("new_seller_requires_approval"), instant(rs.getObject("valid_from", OffsetDateTime.class)),
            instant(rs.getObject("valid_until", OffsetDateTime.class)), rs.getString("consent_text"),
            rs.getBytes("consent_hash"), instant(rs.getObject("approved_at", OffsetDateTime.class)),
            instant(rs.getObject("revoked_at", OffsetDateTime.class)),
            instant(rs.getObject("created_at", OffsetDateTime.class)));

    public MandateRow insert(NewMandate m) {
        UUID id = jdbc.queryForObject("""
                        INSERT INTO mandate (user_id, agent_id, status, currency, per_order_limit_paise,
                                             weekly_limit_paise, ask_above_paise, allowed_categories,
                                             allowed_seller_ids, new_seller_requires_approval, valid_from,
                                             valid_until, consent_text, consent_hash, approved_at, created_at)
                        VALUES (:userId, :agentId, 'ACTIVE', 'INR', :perOrder, :weekly, :askAbove,
                                string_to_array(:categories, ','),
                                CAST(string_to_array(:sellers, ',') AS BIGINT[]),
                                :newSeller, :validFrom, :validUntil, :consentText, :consentHash, :now, :now)
                        RETURNING id
                        """,
                new MapSqlParameterSource("userId", m.userId()).addValue("agentId", m.agentId())
                        .addValue("perOrder", m.perOrderLimitPaise()).addValue("weekly", m.weeklyLimitPaise())
                        .addValue("askAbove", m.askAbovePaise())
                        .addValue("categories", String.join(",", m.allowedCategories()))
                        .addValue("sellers", m.allowedSellerIds().stream().map(String::valueOf)
                                .collect(Collectors.joining(",")))
                        .addValue("newSeller", m.newSellerRequiresApproval())
                        .addValue("validFrom", utc(m.validFrom())).addValue("validUntil", utc(m.validUntil()))
                        .addValue("consentText", m.consentText()).addValue("consentHash", m.consentHash())
                        .addValue("now", utc(m.now())), UUID.class);
        return find(id).orElseThrow();
    }

    public Optional<MandateRow> find(UUID id) {
        return jdbc.query(SELECT + " WHERE m.id = :id", new MapSqlParameterSource("id", id), MANDATE)
                .stream().findFirst();
    }

    /**
     * Reads the mandate with a FOR SHARE lock on the mandate row: concurrent gate runs proceed
     * together, while a revoke waits for them (and they wait for a revoke in progress).
     */
    public Optional<MandateRow> findForShare(UUID id) {
        return jdbc.query(SELECT + " WHERE m.id = :id FOR SHARE OF m", new MapSqlParameterSource("id", id), MANDATE)
                .stream().findFirst();
    }

    public List<MandateRow> listByUser(long userId) {
        return jdbc.query(SELECT + " WHERE m.user_id = :userId ORDER BY m.created_at DESC, m.id",
                new MapSqlParameterSource("userId", userId), MANDATE);
    }

    /** An ACTIVE mandate of this agent that has not yet expired at {@code now}. */
    public boolean hasLiveMandate(UUID agentId, Instant now) {
        Boolean exists = jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM mandate WHERE agent_id = :agentId AND status = 'ACTIVE'
                                       AND valid_until > :now)
                        """,
                new MapSqlParameterSource("agentId", agentId).addValue("now", utc(now)), Boolean.class);
        return Boolean.TRUE.equals(exists);
    }

    /** @return true if an ACTIVE mandate of this user was revoked */
    public boolean revoke(UUID id, long userId, Instant now) {
        return jdbc.update("""
                        UPDATE mandate SET status = 'REVOKED', revoked_at = :now
                        WHERE id = :id AND user_id = :userId AND status = 'ACTIVE'
                        """,
                new MapSqlParameterSource("id", id).addValue("userId", userId).addValue("now", utc(now))) == 1;
    }

    /** Revokes every ACTIVE mandate of the agent (its key was revoked); returns their ids. */
    public List<UUID> revokeAllForAgent(UUID agentId, Instant now) {
        return jdbc.queryForList("""
                        UPDATE mandate SET status = 'REVOKED', revoked_at = :now
                        WHERE agent_id = :agentId AND status = 'ACTIVE'
                        RETURNING id
                        """,
                new MapSqlParameterSource("agentId", agentId).addValue("now", utc(now)), UUID.class)
                .stream().sorted().toList();
    }

    // ---- Weekly periods ----------------------------------------------------------------------

    /**
     * Creates this week's period row if missing, then locks it until commit.
     *
     * @return the amount already reserved this week
     */
    public long lockPeriod(UUID mandateId, LocalDate periodStart) {
        MapSqlParameterSource params = new MapSqlParameterSource("mandateId", mandateId)
                .addValue("periodStart", periodStart);
        jdbc.update("""
                INSERT INTO mandate_period (mandate_id, period_start, spent_paise) VALUES (:mandateId, :periodStart, 0)
                ON CONFLICT (mandate_id, period_start) DO NOTHING
                """, params);
        Long spent = jdbc.queryForObject("""
                SELECT spent_paise FROM mandate_period
                WHERE mandate_id = :mandateId AND period_start = :periodStart FOR UPDATE
                """, params, Long.class);
        return spent == null ? 0 : spent;
    }

    /** Adds to the reserved amount; the caller holds the period row lock. */
    public long reserve(UUID mandateId, LocalDate periodStart, long amountPaise) {
        Long spent = jdbc.queryForObject("""
                        UPDATE mandate_period SET spent_paise = spent_paise + :amount
                        WHERE mandate_id = :mandateId AND period_start = :periodStart
                        RETURNING spent_paise
                        """,
                new MapSqlParameterSource("mandateId", mandateId).addValue("periodStart", periodStart)
                        .addValue("amount", amountPaise), Long.class);
        if (spent == null) {
            throw new IllegalStateException("Locked mandate period vanished.");
        }
        return spent;
    }

    /**
     * Returns a reservation to the week it was made in (a declined or cancelled payment). Locks that
     * week's period row for the rest of the transaction; never goes below zero.
     */
    public long release(UUID mandateId, LocalDate periodStart, long amountPaise) {
        Long spent = jdbc.queryForObject("""
                        UPDATE mandate_period SET spent_paise = spent_paise - :amount
                        WHERE mandate_id = :mandateId AND period_start = :periodStart
                        RETURNING spent_paise
                        """,
                new MapSqlParameterSource("mandateId", mandateId).addValue("periodStart", periodStart)
                        .addValue("amount", amountPaise), Long.class);
        if (spent == null) {
            throw new IllegalStateException("The week a payment reserved budget in has no period row.");
        }
        return spent;
    }

    /** Unlocked read for display (0 when the week has no row yet). */
    public long spent(UUID mandateId, LocalDate periodStart) {
        return jdbc.queryForList("""
                        SELECT spent_paise FROM mandate_period
                        WHERE mandate_id = :mandateId AND period_start = :periodStart
                        """,
                new MapSqlParameterSource("mandateId", mandateId).addValue("periodStart", periodStart), Long.class)
                .stream().findFirst().orElse(0L);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }

    private static List<String> strings(Array array) throws SQLException {
        return Arrays.asList((String[]) array.getArray());
    }

    private static List<Long> longs(Array array) throws SQLException {
        return Arrays.asList((Long[]) array.getArray());
    }
}
