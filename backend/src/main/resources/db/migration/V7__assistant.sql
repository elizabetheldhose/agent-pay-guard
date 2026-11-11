-- Limely Assistant: a managed agent (server-held key), tasks with an immutable trusted scope,
-- pending additions the user must approve, and a replayable event log.

ALTER TABLE agent_key ADD COLUMN managed BOOLEAN NOT NULL DEFAULT FALSE;
-- One live managed agent per user (a revoked one can be replaced).
CREATE UNIQUE INDEX uq_agent_key_managed_user ON agent_key (user_id) WHERE managed AND status = 'ACTIVE';

-- The managed agent's Ed25519 private key (PKCS#8), AES-256-GCM encrypted with a key from the
-- environment (production: a KMS). No API ever selects this table except ManagedAgentSigner.
CREATE TABLE agent_private_key (
    agent_id UUID PRIMARY KEY REFERENCES agent_key(agent_id),
    key_version SMALLINT NOT NULL,
    iv BYTEA NOT NULL CHECK (octet_length(iv) = 12),
    ciphertext BYTEA NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE assistant_task (
    id UUID PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES app_user(id),
    agent_id UUID NOT NULL REFERENCES agent_key(agent_id),
    mandate_id UUID NOT NULL REFERENCES mandate(id),
    message TEXT NOT NULL,
    state VARCHAR(13) NOT NULL CHECK (state IN ('RUNNING', 'AWAITING_USER', 'PAYING', 'DONE', 'FAILED', 'CANCELLED')),
    -- Written once by the intent step, then immutable (trigger below).
    scope_json TEXT NULL,
    max_total_paise BIGINT NULL CHECK (max_total_paise IS NULL OR max_total_paise > 0),
    attempt_id UUID NULL REFERENCES payment_attempt(id),
    payment_requested BOOLEAN NOT NULL DEFAULT FALSE,
    payment_sig VARCHAR(80) NULL,
    tool_calls INTEGER NOT NULL DEFAULT 0 CHECK (tool_calls >= 0),
    input_tokens BIGINT NOT NULL DEFAULT 0,
    output_tokens BIGINT NOT NULL DEFAULT 0,
    -- Estimated model cost in millionths of a US dollar (Bedrock bills in USD).
    est_cost_micro_usd BIGINT NOT NULL DEFAULT 0,
    summary TEXT NULL,
    fail_reason TEXT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    deadline_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_assistant_task_user_created ON assistant_task (user_id, created_at);
-- A user has at most one unfinished task: tasks share one cart.
CREATE UNIQUE INDEX uq_assistant_task_active ON assistant_task (user_id)
    WHERE state IN ('RUNNING', 'AWAITING_USER', 'PAYING');

CREATE FUNCTION assistant_task_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.user_id <> OLD.user_id OR NEW.agent_id <> OLD.agent_id OR NEW.mandate_id <> OLD.mandate_id
       OR NEW.message <> OLD.message OR NEW.created_at <> OLD.created_at
       OR (OLD.scope_json IS NOT NULL AND NEW.scope_json IS DISTINCT FROM OLD.scope_json)
       OR (OLD.max_total_paise IS NOT NULL AND NEW.max_total_paise IS DISTINCT FROM OLD.max_total_paise) THEN
        RAISE EXCEPTION 'assistant_task scope and ownership never change'
            USING ERRCODE = 'insufficient_privilege';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER assistant_task_immutable BEFORE UPDATE ON assistant_task
    FOR EACH ROW EXECUTE FUNCTION assistant_task_immutable();

-- The cart as it was when the task started: those lines count as user-chosen and the agent may
-- never lower or remove them.
CREATE TABLE assistant_task_baseline (
    task_id UUID NOT NULL REFERENCES assistant_task(id),
    product_id BIGINT NOT NULL REFERENCES product(id),
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (task_id, product_id)
);

CREATE TABLE assistant_pending_addition (
    id UUID PRIMARY KEY,
    task_id UUID NOT NULL REFERENCES assistant_task(id),
    product_id BIGINT NOT NULL REFERENCES product(id),
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    reason TEXT NOT NULL,
    state VARCHAR(9) NOT NULL CHECK (state IN ('PENDING', 'APPROVED', 'DECLINED', 'CANCELLED')),
    created_at TIMESTAMPTZ NOT NULL,
    decided_at TIMESTAMPTZ NULL
);
CREATE INDEX idx_assistant_pending_task ON assistant_pending_addition (task_id);

CREATE TABLE assistant_task_event (
    task_id UUID NOT NULL REFERENCES assistant_task(id),
    seq INTEGER NOT NULL CHECK (seq > 0),
    type VARCHAR(24) NOT NULL,
    data_json TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (task_id, seq)
);
