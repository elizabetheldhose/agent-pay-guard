-- Human (whole-cart) payments. A signed-in user can pay for their own cart: the same snapshot -> attempt ->
-- outbox -> executor -> ledger pipeline as an agent payment, but with no agent, no mandate and no weekly budget.
--
-- payer says who is paying. AGENT rows are exactly what they were before (they all keep an agent and a mandate);
-- USER rows have neither, and reserve nothing, so they have no reserved_period_start either.
-- The "one unresolved payment per user" index of V12 is keyed on user_id alone, so it already covers both payers.

ALTER TABLE payment_attempt ADD COLUMN payer VARCHAR(5) NOT NULL DEFAULT 'AGENT'
    CONSTRAINT ck_payment_attempt_payer CHECK (payer IN ('AGENT', 'USER'));
ALTER TABLE payment_attempt ALTER COLUMN payer DROP DEFAULT;

ALTER TABLE payment_attempt ALTER COLUMN agent_id DROP NOT NULL;
ALTER TABLE payment_attempt ALTER COLUMN mandate_id DROP NOT NULL;

ALTER TABLE payment_attempt ADD CONSTRAINT ck_payment_attempt_payer_shape CHECK (
    (payer = 'AGENT' AND agent_id IS NOT NULL AND mandate_id IS NOT NULL)
    OR (payer = 'USER' AND agent_id IS NULL AND mandate_id IS NULL AND reserved_period_start IS NULL));

-- Checked at COMMIT, as before: every APPROVED attempt has an execution state and an outbox row, nothing else does.
-- A reserved week is required for an AGENT payment (the budget it reserved) and forbidden for a USER payment.
CREATE OR REPLACE FUNCTION payment_attempt_execution_check() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    cur payment_attempt%ROWTYPE;
BEGIN
    SELECT * INTO cur FROM payment_attempt WHERE id = NEW.id;
    IF NOT FOUND THEN
        RETURN NULL;
    END IF;
    IF (cur.state = 'APPROVED') <> (cur.execution_state IS NOT NULL)
       OR (cur.state = 'APPROVED' AND cur.payer = 'AGENT') <> (cur.reserved_period_start IS NOT NULL)
       OR (cur.state = 'APPROVED' AND NOT EXISTS (SELECT 1 FROM payment_outbox WHERE attempt_id = cur.id)) THEN
        RAISE EXCEPTION 'payment_attempt % is inconsistent: state=%, payer=%, execution_state=%',
            cur.id, cur.state, cur.payer, cur.execution_state USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END;
$$;

-- The Orders page reads a user's paid orders, newest first.
CREATE INDEX idx_payment_attempt_user_paid ON payment_attempt (user_id, created_at DESC, id DESC)
    WHERE execution_state = 'SUCCEEDED';
