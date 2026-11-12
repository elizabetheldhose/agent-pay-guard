-- One row per model call: the tokens the provider reported and the cost computed from the prices
-- configured at that moment (stored, so changing a price never rewrites history).
-- source: APP = a call made while running a user's task; EVAL = a call made by the evaluation runner.
-- The app-wide daily budget (Sprint 1b) counts APP rows only; the eval runner keeps its own budget.
CREATE TABLE assistant_llm_call (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    task_id UUID NOT NULL REFERENCES assistant_task(id),
    seq INTEGER NOT NULL CHECK (seq > 0),
    source VARCHAR(4) NOT NULL DEFAULT 'APP' CHECK (source IN ('APP', 'EVAL')),
    phase VARCHAR(6) NOT NULL CHECK (phase IN ('INTENT', 'AGENT')),
    provider VARCHAR(16) NOT NULL,
    model_id VARCHAR(128) NOT NULL,
    input_tokens BIGINT NOT NULL CHECK (input_tokens >= 0),
    output_tokens BIGINT NOT NULL CHECK (output_tokens >= 0),
    cost_micro_usd BIGINT NOT NULL CHECK (cost_micro_usd >= 0),
    created_at TIMESTAMPTZ NOT NULL,
    UNIQUE (task_id, seq)
);

CREATE INDEX idx_assistant_llm_call_source_created ON assistant_llm_call (source, created_at);
