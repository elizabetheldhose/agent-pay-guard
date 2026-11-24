-- One unresolved payment per user. While a user has an APPROVED payment whose money is not settled
-- (execution_state PENDING, EXECUTING, UNKNOWN or MANUAL_REVIEW), no second payment may be approved for them,
-- whatever mandate or agent it comes from. The gate checks first (PAYMENT_IN_PROGRESS) and answers with a stored
-- REJECTED decision; this index is the guarantee when two requests race past that check.
--
-- Final states are SUCCEEDED, FAILED and CANCELLED. NEEDS_USER is not unresolved: nothing is reserved or charged
-- until the user approves it, and approving it is gated by the same rule.

-- Fail with a readable message, and change nothing, if existing data already breaks the rule. A payment's state is a
-- money decision, so it is never "fixed" here: settle those payments first (see the README), then run this again.
DO $$
DECLARE
    offenders TEXT;
BEGIN
    SELECT string_agg('user ' || user_id || ' has ' || n, ', ' ORDER BY user_id) INTO offenders
    FROM (SELECT user_id, count(*) AS n
          FROM payment_attempt
          WHERE state = 'APPROVED' AND execution_state IN ('PENDING', 'EXECUTING', 'UNKNOWN', 'MANUAL_REVIEW')
          GROUP BY user_id HAVING count(*) > 1) t;
    IF offenders IS NOT NULL THEN
        RAISE EXCEPTION 'V12: users with more than one unresolved payment: %. Settle them, then migrate again.', offenders;
    END IF;
END $$;

CREATE UNIQUE INDEX uq_payment_attempt_user_unresolved ON payment_attempt (user_id)
    WHERE state = 'APPROVED' AND execution_state IN ('PENDING', 'EXECUTING', 'UNKNOWN', 'MANUAL_REVIEW');
