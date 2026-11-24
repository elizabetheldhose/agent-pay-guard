package io.github.elizabetheldhose.forensic.trust.payment;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * "Does this user have a payment whose money is not settled yet?" One definition, used by the gate, by the approval
 * of a NEEDS_USER attempt and by the assistant before it starts a task.
 *
 * <p>Unresolved means an APPROVED attempt whose execution state is PENDING, EXECUTING, UNKNOWN or MANUAL_REVIEW.
 * It must match the predicate of the partial unique index {@code uq_payment_attempt_user_unresolved} (V12), which
 * is what enforces the rule when two requests race.</p>
 */
@Component
public class UnresolvedPayments {
    public static final String INDEX = "uq_payment_attempt_user_unresolved";
    /** The code in a 409 problem and the one stored in {@code failed_check}. */
    public static final String CODE = "payment_in_progress";
    public static final String FAILED_CHECK = "PAYMENT_IN_PROGRESS";
    public static final String MESSAGE = "Your previous payment is still being confirmed.";

    private final NamedParameterJdbcTemplate jdbc;

    public UnresolvedPayments(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean exists(long userId) {
        Boolean found = jdbc.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM payment_attempt
                                       WHERE user_id = :userId AND state = 'APPROVED'
                                         AND execution_state IN ('PENDING', 'EXECUTING', 'UNKNOWN', 'MANUAL_REVIEW'))
                        """,
                new MapSqlParameterSource("userId", userId), Boolean.class);
        return Boolean.TRUE.equals(found);
    }

    /** True if the failure is the one-unresolved-payment index refusing a second approved payment. */
    public static boolean isViolation(Throwable failure) {
        if (!(failure instanceof DataIntegrityViolationException)) {
            return false;
        }
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            String message = cause.getMessage();
            if (message != null && message.contains(INDEX)) {
                return true;
            }
        }
        return false;
    }
}
