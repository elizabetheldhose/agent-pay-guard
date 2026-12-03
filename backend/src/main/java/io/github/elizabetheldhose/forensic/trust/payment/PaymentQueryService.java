package io.github.elizabetheldhose.forensic.trust.payment;

import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.AgentAttemptStatusDto;
import io.github.elizabetheldhose.forensic.trust.dto.TrustDtos.PaymentDto;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Read-only views of payment execution for the shopper's Limits page and for the agent. */
@Service
public class PaymentQueryService {
    private final NamedParameterJdbcTemplate jdbc;

    public PaymentQueryService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The user's most recent approved AGENT attempts (the Limits page; their own checkouts are orders) with what happened to the money, newest first. */
    @Transactional(readOnly = true)
    public List<PaymentDto> recent(long userId, int limit) {
        return jdbc.query("""
                        SELECT pa.id, a.name AS agent_name, pa.amount_paise, pa.execution_state,
                               pa.reserved_period_start, pa.created_at, pa.executed_at
                        FROM payment_attempt pa JOIN agent_key a ON a.agent_id = pa.agent_id
                        WHERE pa.user_id = :userId AND pa.state = 'APPROVED' AND pa.payer = 'AGENT'
                        ORDER BY pa.created_at DESC, pa.id LIMIT :limit
                        """,
                new MapSqlParameterSource("userId", userId).addValue("limit", limit),
                (rs, n) -> new PaymentDto(rs.getObject("id", UUID.class), rs.getString("agent_name"),
                        rs.getLong("amount_paise"), rs.getString("execution_state"),
                        rs.getObject("reserved_period_start", LocalDate.class),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                        Optional.ofNullable(rs.getObject("executed_at", OffsetDateTime.class))
                                .map(OffsetDateTime::toInstant).orElse(null)));
    }

    /** One attempt of this agent: the gate decision and, if approved, what happened to the payment. */
    @Transactional(readOnly = true)
    public Optional<AgentAttemptStatusDto> forAgent(UUID agentId, UUID attemptId) {
        return jdbc.query("""
                        SELECT id, state, execution_state, failed_check, reason FROM payment_attempt
                        WHERE id = :id AND agent_id = :agentId
                        """,
                new MapSqlParameterSource("id", attemptId).addValue("agentId", agentId),
                (rs, n) -> new AgentAttemptStatusDto(rs.getObject("id", UUID.class), rs.getString("state"),
                        rs.getString("execution_state"), rs.getString("failed_check"), rs.getString("reason")))
                .stream().findFirst();
    }
}
