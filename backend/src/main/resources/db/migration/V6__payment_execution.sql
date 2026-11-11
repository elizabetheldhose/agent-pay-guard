-- Payment execution: an APPROVED attempt is paid exactly once through an outbox.
--
-- payment_attempt.state stays the GATE decision (APPROVED forever), so the "a snapshot pays at most
-- once" index, check 5 and the idempotent replay answer are untouched. What happens to the money
-- lives in execution_state:
--   PENDING -> EXECUTING -> SUCCEEDED | FAILED | UNKNOWN
--   UNKNOWN -> SUCCEEDED | FAILED | MANUAL_REVIEW
--   PENDING -> CANCELLED (the mandate or agent was revoked before any charge started)
-- reserved_period_start is the IST week whose budget was reserved, so a release always returns the
-- amount to that week even if the calendar has moved on.

ALTER TABLE payment_attempt
    ADD COLUMN execution_state VARCHAR(13) NULL,
    ADD COLUMN reserved_period_start DATE NULL,
    ADD COLUMN executed_at TIMESTAMPTZ NULL;

ALTER TABLE payment_attempt ADD CONSTRAINT ck_payment_attempt_execution_state
    CHECK (execution_state IN ('PENDING', 'EXECUTING', 'SUCCEEDED', 'FAILED', 'UNKNOWN', 'MANUAL_REVIEW', 'CANCELLED'));
ALTER TABLE payment_attempt ADD CONSTRAINT ck_payment_attempt_reserved_monday
    CHECK (reserved_period_start IS NULL OR EXTRACT(ISODOW FROM reserved_period_start) = 1);

-- Payments approved before this migration were never sent to a processor. They are NOT paid by
-- surprise: they go to MANUAL_REVIEW with their reservation kept.
UPDATE payment_attempt
SET execution_state = 'MANUAL_REVIEW',
    reserved_period_start = (date_trunc('week', decided_at AT TIME ZONE 'Asia/Kolkata'))::date
WHERE state = 'APPROVED';

CREATE TABLE payment_outbox (
    attempt_id UUID PRIMARY KEY REFERENCES payment_attempt(id),
    -- Sent to the processor as the idempotency key. Generated once; never changes.
    processor_key UUID NOT NULL UNIQUE,
    status VARCHAR(7) NOT NULL CHECK (status IN ('PENDING', 'DONE')),
    -- Rounds that ended without an answer (timeout, 5xx, connection error, executor crash).
    tries INTEGER NOT NULL DEFAULT 0 CHECK (tries >= 0),
    next_run_at TIMESTAMPTZ NOT NULL,
    lease_until TIMESTAMPTZ NULL,
    -- Fences a stale executor: a result is saved only by the holder of the current token.
    lease_token UUID NULL,
    last_error TEXT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_payment_outbox_due ON payment_outbox (next_run_at) WHERE status = 'PENDING';

INSERT INTO payment_outbox (attempt_id, processor_key, status, tries, next_run_at, last_error, created_at)
SELECT id, gen_random_uuid(), 'DONE', 0, created_at, 'approved before payment execution existed', created_at
FROM payment_attempt WHERE state = 'APPROVED';

CREATE FUNCTION payment_outbox_key_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.processor_key IS DISTINCT FROM OLD.processor_key THEN
        RAISE EXCEPTION 'payment_outbox.processor_key never changes'
            USING ERRCODE = 'insufficient_privilege';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER payment_outbox_key_immutable BEFORE UPDATE ON payment_outbox
    FOR EACH ROW EXECUTE FUNCTION payment_outbox_key_immutable();

-- Checked at COMMIT (the gate writes state and execution_state in separate statements): every
-- APPROVED attempt has an execution state, a reserved week and an outbox row; nothing else does.
-- A deferred trigger sees NEW as of each statement, so it re-reads the row as it is at commit.
CREATE FUNCTION payment_attempt_execution_check() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    cur payment_attempt%ROWTYPE;
BEGIN
    SELECT * INTO cur FROM payment_attempt WHERE id = NEW.id;
    IF NOT FOUND THEN
        RETURN NULL;
    END IF;
    IF (cur.state = 'APPROVED') <> (cur.execution_state IS NOT NULL)
       OR (cur.state = 'APPROVED') <> (cur.reserved_period_start IS NOT NULL)
       OR (cur.state = 'APPROVED' AND NOT EXISTS (SELECT 1 FROM payment_outbox WHERE attempt_id = cur.id)) THEN
        RAISE EXCEPTION 'payment_attempt % is inconsistent: state=%, execution_state=%',
            cur.id, cur.state, cur.execution_state USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER payment_attempt_execution_check
    AFTER INSERT OR UPDATE ON payment_attempt
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION payment_attempt_execution_check();
