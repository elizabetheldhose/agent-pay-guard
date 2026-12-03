package io.github.elizabetheldhose.forensic.trust.payment;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Plain SQL over {@code payment_attempt.execution_state} and {@code payment_outbox}.
 *
 * <p>Lock order (see {@code MandateRepository}): payment_attempt and payment_outbox are always
 * locked together in ONE statement ({@code FOR UPDATE OF pa, o}), before mandate_period and the
 * ledger head. The claim uses SKIP LOCKED, so it never waits on a row another executor holds.</p>
 */
@Repository
public class PaymentRepository {
    private final NamedParameterJdbcTemplate jdbc;

    public PaymentRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * An attempt joined with its outbox row. For a {@code USER} payment (a person paying their own cart) there is no
     * agent, mandate or reserved week: those three are null, and nothing was reserved, so nothing is ever released.
     */
    public record PaymentRow(UUID attemptId, long userId, UUID agentId, UUID mandateId, long amountPaise,
                             UUID processorKey, String executionState, LocalDate reservedPeriodStart, int tries,
                             UUID leaseToken, Instant leaseUntil, String outboxStatus, String payer) {
        public static final String AGENT = "AGENT";
        public static final String USER = "USER";

        /** True if this payment reserved weekly budget (an agent payment), which a failure must give back. */
        public boolean reservesBudget() {
            return AGENT.equals(payer);
        }
    }

    private static final String SELECT = """
            SELECT pa.id, pa.user_id, pa.agent_id, pa.mandate_id, pa.amount_paise, o.processor_key,
                   pa.execution_state, pa.reserved_period_start, o.tries, o.lease_token, o.lease_until, o.status, pa.payer
            FROM payment_outbox o JOIN payment_attempt pa ON pa.id = o.attempt_id
            """;

    private static final RowMapper<PaymentRow> ROW = (rs, n) -> new PaymentRow(rs.getObject("id", UUID.class),
            rs.getLong("user_id"), rs.getObject("agent_id", UUID.class), rs.getObject("mandate_id", UUID.class),
            rs.getLong("amount_paise"), rs.getObject("processor_key", UUID.class), rs.getString("execution_state"),
            rs.getObject("reserved_period_start", LocalDate.class), rs.getInt("tries"),
            rs.getObject("lease_token", UUID.class),
            Optional.ofNullable(rs.getObject("lease_until", OffsetDateTime.class)).map(OffsetDateTime::toInstant)
                    .orElse(null),
            rs.getString("status"), rs.getString("payer"));

    /**
     * Marks an attempt PENDING for payment and writes its outbox row, with a processor key that is
     * generated here, once, and never changes. Called in the SAME transaction that approves the
     * attempt and reserves the budget.
     */
    public void enqueue(UUID attemptId, LocalDate reservedPeriodStart, Instant now) {
        jdbc.update("UPDATE payment_attempt SET execution_state = 'PENDING', reserved_period_start = :week WHERE id = :id",
                new MapSqlParameterSource("id", attemptId).addValue("week", reservedPeriodStart));
        jdbc.update("""
                        INSERT INTO payment_outbox (attempt_id, processor_key, status, tries, next_run_at, created_at)
                        VALUES (:id, gen_random_uuid(), 'PENDING', 0, :now, :now)
                        """,
                new MapSqlParameterSource("id", attemptId).addValue("now", utc(now)));
    }

    /**
     * Locks the next payment that is due: never held by a live lease, in order of next_run_at. While the circuit
     * breaker is open, payments that have not been charged yet (PENDING) are skipped.
     */
    public Optional<PaymentRow> lockNextDue(Instant now, boolean breakerOpen) {
        return jdbc.query(SELECT + """
                        WHERE o.status = 'PENDING' AND o.next_run_at <= :now
                          AND (o.lease_until IS NULL OR o.lease_until <= :now)
                          AND (NOT CAST(:breakerOpen AS BOOLEAN) OR pa.execution_state <> 'PENDING')
                        ORDER BY o.next_run_at, o.attempt_id
                        LIMIT 1
                        FOR UPDATE OF o, pa SKIP LOCKED
                        """,
                new MapSqlParameterSource("now", utc(now)).addValue("breakerOpen", breakerOpen), ROW)
                .stream().findFirst();
    }

    public Optional<PaymentRow> lock(UUID attemptId) {
        return jdbc.query(SELECT + " WHERE o.attempt_id = :id FOR UPDATE OF o, pa",
                new MapSqlParameterSource("id", attemptId), ROW).stream().findFirst();
    }

    /** Unlocked read, for display and tests. */
    public Optional<PaymentRow> find(UUID attemptId) {
        return jdbc.query(SELECT + " WHERE o.attempt_id = :id", new MapSqlParameterSource("id", attemptId), ROW)
                .stream().findFirst();
    }

    /** PENDING payments of one mandate, locked, oldest first. Only PENDING: a charge already under way is never cancelled. */
    public List<PaymentRow> lockPendingForMandate(UUID mandateId) {
        return jdbc.query(SELECT + """
                        WHERE pa.mandate_id = :id AND pa.execution_state = 'PENDING' AND o.status = 'PENDING'
                        ORDER BY pa.id FOR UPDATE OF o, pa
                        """, new MapSqlParameterSource("id", mandateId), ROW);
    }

    public List<PaymentRow> lockPendingForAgent(UUID agentId) {
        return jdbc.query(SELECT + """
                        WHERE pa.agent_id = :id AND pa.execution_state = 'PENDING' AND o.status = 'PENDING'
                        ORDER BY pa.id FOR UPDATE OF o, pa
                        """, new MapSqlParameterSource("id", agentId), ROW);
    }

    /** Gives the payment to one executor until {@code leaseUntil}. */
    public void lease(UUID attemptId, String executionState, int tries, Instant leaseUntil, UUID token) {
        jdbc.update("UPDATE payment_attempt SET execution_state = :state WHERE id = :id",
                new MapSqlParameterSource("id", attemptId).addValue("state", executionState));
        jdbc.update("UPDATE payment_outbox SET tries = :tries, lease_until = :until, lease_token = :token WHERE attempt_id = :id",
                new MapSqlParameterSource("id", attemptId).addValue("tries", tries)
                        .addValue("until", utc(leaseUntil)).addValue("token", token));
    }

    /** Ends the payment's life in the outbox: terminal state, row DONE, lease dropped. */
    public void finish(UUID attemptId, String executionState, Instant executedAt, String lastError) {
        jdbc.update("UPDATE payment_attempt SET execution_state = :state, executed_at = :at WHERE id = :id",
                new MapSqlParameterSource("id", attemptId).addValue("state", executionState)
                        .addValue("at", executedAt == null ? null : utc(executedAt)));
        jdbc.update("""
                        UPDATE payment_outbox SET status = 'DONE', lease_until = NULL, lease_token = NULL, last_error = :error
                        WHERE attempt_id = :id
                        """,
                new MapSqlParameterSource("id", attemptId).addValue("error", lastError));
    }

    /** Like {@link #finish} but also records the final number of tries (MANUAL_REVIEW). */
    public void finish(UUID attemptId, String executionState, Instant executedAt, String lastError, int tries) {
        finish(attemptId, executionState, executedAt, lastError);
        jdbc.update("UPDATE payment_outbox SET tries = :tries WHERE attempt_id = :id",
                new MapSqlParameterSource("id", attemptId).addValue("tries", tries));
    }

    /** The round ended without an answer: stay UNKNOWN and ask again at {@code nextRun}. */
    public void retryLater(UUID attemptId, String executionState, int tries, Instant nextRun, String lastError) {
        jdbc.update("UPDATE payment_attempt SET execution_state = :state WHERE id = :id",
                new MapSqlParameterSource("id", attemptId).addValue("state", executionState));
        jdbc.update("""
                        UPDATE payment_outbox SET tries = :tries, next_run_at = :next, last_error = :error,
                                                  lease_until = NULL, lease_token = NULL
                        WHERE attempt_id = :id
                        """,
                new MapSqlParameterSource("id", attemptId).addValue("tries", tries).addValue("next", utc(nextRun))
                        .addValue("error", lastError));
    }

    /** Puts the payment back without counting a try (a re-send was held back by the circuit breaker). */
    public void defer(UUID attemptId, Instant nextRun) {
        jdbc.update("""
                        UPDATE payment_outbox SET next_run_at = :next, lease_until = NULL, lease_token = NULL
                        WHERE attempt_id = :id
                        """,
                new MapSqlParameterSource("id", attemptId).addValue("next", utc(nextRun)));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
