-- Agent revocation, 24-hour expiry of attempts waiting for the user, and indexes for the
-- housekeeping job (TrustHousekeeping).

ALTER TABLE agent_key ADD COLUMN revoked_at TIMESTAMPTZ NULL;
ALTER TABLE agent_key ADD CONSTRAINT ck_agent_key_revoked CHECK ((status = 'REVOKED') = (revoked_at IS NOT NULL));

-- EXPIRED: a NEEDS_USER attempt the user did not decide within 24 hours. It can no longer be approved.
ALTER TABLE payment_attempt DROP CONSTRAINT payment_attempt_state_check;
ALTER TABLE payment_attempt ADD CONSTRAINT payment_attempt_state_check
    CHECK (state IN ('RECEIVED', 'APPROVED', 'NEEDS_USER', 'REJECTED', 'EXPIRED'));

CREATE INDEX idx_payment_attempt_needs_user_created ON payment_attempt (created_at) WHERE state = 'NEEDS_USER';
CREATE INDEX idx_used_nonce_seen_at ON used_nonce (seen_at);
