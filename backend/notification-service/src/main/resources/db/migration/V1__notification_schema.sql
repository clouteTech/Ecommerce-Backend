-- notification_db. Approved: notification_templates 6, notifications 7 (names inferred from counts).
-- Added (not approved): extra columns marked "added", processed_events (consumer idempotency), outbox_events.
-- user_id is a LOGICAL reference to identity_db.users.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE notification_templates (
    id      UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    code    VARCHAR(40)  NOT NULL UNIQUE,
    channel VARCHAR(10)  NOT NULL CONSTRAINT chk_tpl_channel CHECK (channel IN ('EMAIL','IN_APP')),
    subject VARCHAR(150) NOT NULL,
    body    VARCHAR(2000) NOT NULL,
    status  VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_tpl_status CHECK (status IN ('ACTIVE','INACTIVE')),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()          -- added
);

CREATE TABLE notifications (
    id         UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id    UUID,                                         -- NULL for the admin audience (shared feed)
    channel    VARCHAR(10)  NOT NULL CONSTRAINT chk_n_channel CHECK (channel IN ('EMAIL','IN_APP')),
    title      VARCHAR(150) NOT NULL,
    body       VARCHAR(2000) NOT NULL,
    status     VARCHAR(10)  NOT NULL CONSTRAINT chk_n_status CHECK (status IN ('UNREAD','READ','SENT','FAILED')),
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    template_code VARCHAR(40) NOT NULL,                      -- added
    audience   VARCHAR(10)  NOT NULL DEFAULT 'USER' CONSTRAINT chk_n_audience CHECK (audience IN ('USER','ADMINS')), -- added
    read_at    TIMESTAMPTZ,                                  -- added
    email_to   VARCHAR(255),                                 -- added
    error      VARCHAR(300),                                 -- added
    link       VARCHAR(200),                                 -- added: where the app should open when clicked
    dedupe_key VARCHAR(200) NOT NULL UNIQUE,                 -- added: event id + recipient + channel -> a replayed event never notifies twice
    CONSTRAINT chk_audience_user CHECK ((audience = 'USER' AND user_id IS NOT NULL) OR audience = 'ADMINS')
);
CREATE INDEX idx_notifications_user ON notifications (user_id, channel, created_at DESC);
CREATE INDEX idx_notifications_admin ON notifications (audience, created_at DESC);

CREATE TABLE processed_events (
    event_id   UUID        PRIMARY KEY,
    event_type VARCHAR(60) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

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