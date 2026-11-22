-- Assistant safety caps (Sprint 1b): per-task limits, a new final state, active-time tracking,
-- timed-out model calls and a cheap daily-spend query.

-- STOPPED_LIMIT: the task hit a safety cap (calls, tokens, time, payments) or the daily budget.
-- Distinct from FAILED. 'STOPPED_LIMIT' is exactly 13 characters, the width of the state column.
ALTER TABLE assistant_task DROP CONSTRAINT assistant_task_state_check;
ALTER TABLE assistant_task ADD CONSTRAINT assistant_task_state_check
    CHECK (state IN ('RUNNING', 'AWAITING_USER', 'PAYING', 'DONE', 'FAILED', 'CANCELLED', 'STOPPED_LIMIT'));

-- Model calls made and model-initiated payment requests, counted per task (one throttled-and-retried
-- call is one model call).
ALTER TABLE assistant_task ADD COLUMN model_calls INTEGER NOT NULL DEFAULT 0 CHECK (model_calls >= 0);
ALTER TABLE assistant_task ADD COLUMN payment_requests INTEGER NOT NULL DEFAULT 0 CHECK (payment_requests >= 0);

-- Active running time. Only time spent in RUNNING counts toward the time cap; time waiting for the user
-- (AWAITING_USER) or for a payment (PAYING) does not. active_ms is the total of closed RUNNING segments;
-- running_since is the start of the current one (NULL whenever the task is not RUNNING).
ALTER TABLE assistant_task ADD COLUMN active_ms BIGINT NOT NULL DEFAULT 0 CHECK (active_ms >= 0);
ALTER TABLE assistant_task ADD COLUMN running_since TIMESTAMPTZ NULL;
UPDATE assistant_task SET running_since = updated_at WHERE state = 'RUNNING';

-- deadline_at was a fixed created_at + 90 s; the time cap now uses active time, so nothing reads it.
-- Left in place (nullable, no longer written) and dropped in a later migration.
ALTER TABLE assistant_task ALTER COLUMN deadline_at DROP NOT NULL;

-- Which limit stopped the task, the configured value and the observed value (units depend on the limit:
-- calls, tokens, seconds, requests, or micro-USD for the daily budget).
ALTER TABLE assistant_task ADD COLUMN limit_kind VARCHAR(13) NULL
    CHECK (limit_kind IS NULL OR limit_kind IN ('CALLS', 'TOKENS', 'TIME', 'PAYMENTS', 'DAILY_BUDGET'));
ALTER TABLE assistant_task ADD COLUMN limit_value BIGINT NULL;
ALTER TABLE assistant_task ADD COLUMN limit_observed BIGINT NULL;
ALTER TABLE assistant_task ADD CONSTRAINT ck_assistant_task_limit
    CHECK ((state = 'STOPPED_LIMIT') = (limit_kind IS NOT NULL));

-- A call that did not answer within the per-call timeout is logged with an ESTIMATED cost (estimated
-- input tokens plus the maximum output tokens), so it still counts toward the daily budget.
ALTER TABLE assistant_llm_call ADD COLUMN timed_out BOOLEAN NOT NULL DEFAULT FALSE;

-- The daily budget sums cost_micro_usd of APP rows for one IST day: a partial covering index keeps that
-- an index-only scan of just today's APP rows.
CREATE INDEX idx_assistant_llm_call_app_cost ON assistant_llm_call (created_at) INCLUDE (cost_micro_usd)
    WHERE source = 'APP';
