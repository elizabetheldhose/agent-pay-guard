-- InstantTrust core: agent keys, mandates, weekly spend, cart snapshots, payment attempts,
-- replay protection and a per-user tamper-evident ledger. Money is integer paise.
-- Timestamps are stored in UTC; weekly periods are calendar weeks in Asia/Kolkata (see IstWeek).

-- An AI agent acting for one user. Only the Ed25519 PUBLIC key is ever stored.
CREATE TABLE agent_key (
    agent_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id BIGINT NOT NULL REFERENCES app_user(id),
    name VARCHAR(60) NOT NULL,
    -- X.509 SubjectPublicKeyInfo DER of an Ed25519 key (44 bytes).
    public_key BYTEA NOT NULL UNIQUE CHECK (octet_length(public_key) = 44),
    status VARCHAR(8) NOT NULL CHECK (status IN ('ACTIVE', 'REVOKED')),
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_agent_key_user ON agent_key (user_id);

-- What the user allowed one agent to spend. EXPIRED is normally derived from valid_until on read;
-- the stored status only ever moves ACTIVE -> REVOKED.
CREATE TABLE mandate (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id BIGINT NOT NULL REFERENCES app_user(id),
    agent_id UUID NOT NULL REFERENCES agent_key(agent_id),
    status VARCHAR(8) NOT NULL CHECK (status IN ('ACTIVE', 'REVOKED', 'EXPIRED')),
    currency CHAR(3) NOT NULL CHECK (currency = 'INR'),
    per_order_limit_paise BIGINT NOT NULL CHECK (per_order_limit_paise > 0),
    weekly_limit_paise BIGINT NOT NULL CHECK (weekly_limit_paise >= per_order_limit_paise),
    ask_above_paise BIGINT NOT NULL CHECK (ask_above_paise >= 0 AND ask_above_paise <= per_order_limit_paise),
    allowed_categories TEXT[] NOT NULL CHECK (cardinality(allowed_categories) > 0),
    allowed_seller_ids BIGINT[] NOT NULL,
    new_seller_requires_approval BOOLEAN NOT NULL,
    valid_from TIMESTAMPTZ NOT NULL,
    valid_until TIMESTAMPTZ NOT NULL CHECK (valid_until > valid_from),
    -- The exact text the user approved, and SHA-256 of its UTF-8 bytes.
    consent_text TEXT NOT NULL,
    consent_hash BYTEA NOT NULL CHECK (octet_length(consent_hash) = 32),
    approved_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_mandate_revoked CHECK ((status = 'REVOKED') = (revoked_at IS NOT NULL))
);

CREATE INDEX idx_mandate_user ON mandate (user_id);
CREATE INDEX idx_mandate_agent ON mandate (agent_id);

-- Amount RESERVED by approved attempts in one IST calendar week (period_start = that Monday).
CREATE TABLE mandate_period (
    mandate_id UUID NOT NULL REFERENCES mandate(id),
    period_start DATE NOT NULL CHECK (EXTRACT(ISODOW FROM period_start) = 1),
    spent_paise BIGINT NOT NULL DEFAULT 0 CHECK (spent_paise >= 0),
    CONSTRAINT uq_mandate_period UNIQUE (mandate_id, period_start)
);

-- A frozen copy of the user's cart at CURRENT catalog prices. Immutable (trigger below).
CREATE TABLE cart_snapshot (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id BIGINT NOT NULL REFERENCES app_user(id),
    agent_id UUID NULL REFERENCES agent_key(agent_id),
    currency CHAR(3) NOT NULL CHECK (currency = 'INR'),
    item_total_paise BIGINT NOT NULL CHECK (item_total_paise > 0),
    delivery_fee_paise BIGINT NOT NULL CHECK (delivery_fee_paise >= 0),
    handling_fee_paise BIGINT NOT NULL CHECK (handling_fee_paise >= 0),
    total_paise BIGINT NOT NULL CHECK (total_paise = item_total_paise + delivery_fee_paise + handling_fee_paise),
    snapshot_hash BYTEA NOT NULL CHECK (octet_length(snapshot_hash) = 32),
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_cart_snapshot_user ON cart_snapshot (user_id);

CREATE TABLE cart_snapshot_line (
    snapshot_id UUID NOT NULL REFERENCES cart_snapshot(id),
    product_id BIGINT NOT NULL REFERENCES product(id),
    product_slug VARCHAR(120) NOT NULL,
    product_name VARCHAR(180) NOT NULL,
    seller_id BIGINT NOT NULL REFERENCES seller(id),
    category_slug VARCHAR(80) NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    unit_price_paise INTEGER NOT NULL CHECK (unit_price_paise >= 0),
    CONSTRAINT pk_cart_snapshot_line PRIMARY KEY (snapshot_id, product_id)
);

CREATE FUNCTION trust_reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only: % is not allowed', TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'insufficient_privilege';
END;
$$;

CREATE TRIGGER cart_snapshot_immutable BEFORE UPDATE OR DELETE ON cart_snapshot
    FOR EACH ROW EXECUTE FUNCTION trust_reject_change();
CREATE TRIGGER cart_snapshot_line_immutable BEFORE UPDATE OR DELETE ON cart_snapshot_line
    FOR EACH ROW EXECUTE FUNCTION trust_reject_change();

-- One agent request to pay. Only requests with a valid agent signature are stored.
CREATE TABLE payment_attempt (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    idempotency_key VARCHAR(64) NOT NULL UNIQUE,
    user_id BIGINT NOT NULL REFERENCES app_user(id),
    agent_id UUID NOT NULL REFERENCES agent_key(agent_id),
    mandate_id UUID NOT NULL REFERENCES mandate(id),
    -- NULL when the request named a snapshot that does not exist or belongs to someone else.
    snapshot_id UUID NULL REFERENCES cart_snapshot(id),
    amount_paise BIGINT NOT NULL,
    -- SHA-256 of the agent id and the signed canonical string; identifies the payload.
    payload_hash BYTEA NOT NULL CHECK (octet_length(payload_hash) = 32),
    state VARCHAR(10) NOT NULL CHECK (state IN ('RECEIVED', 'APPROVED', 'NEEDS_USER', 'REJECTED')),
    failed_check VARCHAR(24) NULL,
    reason TEXT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    decided_at TIMESTAMPTZ NULL
);

CREATE INDEX idx_payment_attempt_user_state ON payment_attempt (user_id, state);
-- Backstop for gate check 5: a snapshot pays for at most one approved attempt.
CREATE UNIQUE INDEX uq_payment_attempt_snapshot_approved ON payment_attempt (snapshot_id)
    WHERE state = 'APPROVED';

-- Replay protection: an agent may use each nonce once (attempts and snapshot requests alike).
CREATE TABLE used_nonce (
    agent_id UUID NOT NULL REFERENCES agent_key(agent_id),
    nonce VARCHAR(64) NOT NULL,
    seen_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_used_nonce UNIQUE (agent_id, nonce)
);

-- Tamper-evident ledger: one hash chain per user. ledger_head is the chain's lock and tip;
-- appends lock it FOR UPDATE so a user's entries are written one at a time.
CREATE TABLE ledger_head (
    user_id BIGINT PRIMARY KEY REFERENCES app_user(id),
    last_seq BIGINT NOT NULL CHECK (last_seq >= 0),
    last_hash BYTEA NOT NULL CHECK (octet_length(last_hash) = 32)
);

CREATE TABLE ledger_entry (
    user_id BIGINT NOT NULL REFERENCES app_user(id),
    seq BIGINT NOT NULL CHECK (seq > 0),
    type VARCHAR(32) NOT NULL,
    -- Canonical JSON exactly as hashed. TEXT, not JSONB: JSONB would normalise it.
    payload_json TEXT NOT NULL,
    prev_hash BYTEA NOT NULL CHECK (octet_length(prev_hash) = 32),
    hash BYTEA NOT NULL CHECK (octet_length(hash) = 32),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT pk_ledger_entry PRIMARY KEY (user_id, seq)
);

CREATE TRIGGER ledger_entry_append_only BEFORE UPDATE OR DELETE ON ledger_entry
    FOR EACH ROW EXECUTE FUNCTION trust_reject_change();
CREATE TRIGGER ledger_entry_no_truncate BEFORE TRUNCATE ON ledger_entry
    FOR EACH STATEMENT EXECUTE FUNCTION trust_reject_change();
