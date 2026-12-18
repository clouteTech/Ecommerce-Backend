-- audit_db. Approved: audit_logs 10, admin_activity_logs 4, security_audit_logs 3, configuration_change_logs 5 (names inferred from counts).
-- Added (not approved): extra columns marked "added", audit_cursors (pull position for the identity security-event feed).
-- Audit tables are append-only: the service has no update/delete path, and a trigger refuses both.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE audit_logs (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    event_id      UUID         NOT NULL UNIQUE,                 -- the Kafka event id: a replayed event is stored once
    event_type    VARCHAR(60)  NOT NULL,
    source_service VARCHAR(40) NOT NULL,
    aggregate_id  VARCHAR(60)  NOT NULL,
    actor_id      VARCHAR(60),
    summary       VARCHAR(300) NOT NULL,
    payload       JSONB        NOT NULL,
    occurred_at   TIMESTAMPTZ  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()          -- added
);
CREATE INDEX idx_audit_time ON audit_logs (occurred_at DESC);
CREATE INDEX idx_audit_type ON audit_logs (event_type, occurred_at DESC);
CREATE INDEX idx_audit_source ON audit_logs (source_service, occurred_at DESC);
CREATE INDEX idx_audit_aggregate ON audit_logs (aggregate_id);

CREATE TABLE admin_activity_logs (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_user_id VARCHAR(60)  NOT NULL,
    action        VARCHAR(60)  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    detail        VARCHAR(300) NOT NULL DEFAULT ''             -- added
);
CREATE INDEX idx_admin_activity ON admin_activity_logs (admin_user_id, created_at DESC);

CREATE TABLE security_audit_logs (
    id         UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    event_type VARCHAR(60) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    source_event_id UUID   NOT NULL UNIQUE,                    -- added: identity event id
    user_id    VARCHAR(60),                                    -- added
    severity   VARCHAR(10) NOT NULL DEFAULT 'INFO'             -- added
);
CREATE INDEX idx_security_time ON security_audit_logs (created_at DESC);

CREATE TABLE configuration_change_logs (
    id         UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    config_key VARCHAR(100) NOT NULL,
    old_value  VARCHAR(500),
    new_value  VARCHAR(500),
    changed_by VARCHAR(60)  NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),            -- added
    event_id   UUID         NOT NULL UNIQUE                    -- added
);
CREATE INDEX idx_config_log ON configuration_change_logs (created_at DESC);

CREATE TABLE audit_cursors (
    name       VARCHAR(40) PRIMARY KEY,
    position   TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
INSERT INTO audit_cursors (name, position) VALUES ('identity-security-events', now() - interval '30 days');

CREATE FUNCTION refuse_audit_change() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'audit records cannot be changed or deleted'; END $$;
CREATE TRIGGER trg_audit_immutable BEFORE UPDATE OR DELETE ON audit_logs FOR EACH ROW EXECUTE FUNCTION refuse_audit_change();
CREATE TRIGGER trg_admin_activity_immutable BEFORE UPDATE OR DELETE ON admin_activity_logs FOR EACH ROW EXECUTE FUNCTION refuse_audit_change();
CREATE TRIGGER trg_security_immutable BEFORE UPDATE OR DELETE ON security_audit_logs FOR EACH ROW EXECUTE FUNCTION refuse_audit_change();
CREATE TRIGGER trg_config_log_immutable BEFORE UPDATE OR DELETE ON configuration_change_logs FOR EACH ROW EXECUTE FUNCTION refuse_audit_change();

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