-- guest_db. Approved: guest_sessions 7, session_activity_logs 5 (names inferred from counts). Redis holds the live session key (TTL) for fast validation.
-- Added (not approved): guest_sessions.expires_at, session_activity_logs.detail, outbox_events. No IP address or raw user agent is ever stored.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE guest_sessions (
    id                UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    session_key       VARCHAR(64)  NOT NULL UNIQUE,
    status            VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_gs_status CHECK (status IN ('ACTIVE','CONVERTED','EXPIRED')),
    user_agent_hash   VARCHAR(64),
    first_seen_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_seen_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    converted_user_id UUID,
    expires_at        TIMESTAMPTZ  NOT NULL                       -- added
);
CREATE INDEX idx_gs_status ON guest_sessions (status, last_seen_at DESC);

CREATE TABLE session_activity_logs (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    session_id    UUID         NOT NULL REFERENCES guest_sessions (id),
    activity_type VARCHAR(20)  NOT NULL CONSTRAINT chk_act_type CHECK (activity_type IN ('PAGE_VIEW','SEARCH','PRODUCT_VIEW','CATEGORY_VIEW','ADD_TO_CART')),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    reference     VARCHAR(120),
    detail        VARCHAR(200)                                    -- added
);
CREATE INDEX idx_sal_session ON session_activity_logs (session_id, created_at);
CREATE INDEX idx_sal_type ON session_activity_logs (activity_type, created_at DESC);

CREATE TABLE outbox_events (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    aggregate_id  UUID         NOT NULL,
    event_type    VARCHAR(60)  NOT NULL,
    event_version INTEGER      NOT NULL DEFAULT 1,
    payload       JSONB        NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at  TIMESTAMPTZ
);
CREATE INDEX idx_outbox_unpublished ON outbox_events (created_at) WHERE published_at IS NULL;