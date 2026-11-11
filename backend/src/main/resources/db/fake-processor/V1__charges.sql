-- The FAKE payment processor's own tables (dev and test profiles only), in their own schema and
-- their own Flyway history. The application reaches it over HTTP only.

CREATE TABLE charge (
    key UUID PRIMARY KEY,
    amount_paise BIGINT NOT NULL,
    currency CHAR(3) NOT NULL,
    status VARCHAR(9) NOT NULL CHECK (status IN ('SUCCEEDED', 'DECLINED')),
    -- How many times the same key was sent: shows that a retry happened and was NOT charged again.
    request_count INTEGER NOT NULL DEFAULT 1,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE fault (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    mode VARCHAR(24) NOT NULL,
    sticky BOOLEAN NOT NULL
);

INSERT INTO fault (id, mode, sticky) VALUES (1, 'NONE', FALSE);
