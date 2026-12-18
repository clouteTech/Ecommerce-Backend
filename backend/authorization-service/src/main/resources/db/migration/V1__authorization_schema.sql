-- authorization_db : approved tables roles(7) permissions(6) role_permissions(3) user_roles(7) access_policies(10)
-- + permission_audit_logs(9, from the complete architecture diagram) + standard outbox_events.
-- user_id / assigned_by / approved_by are LOGICAL references to identity_db.users (no cross-database FK).
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE roles (
    id         UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    code       VARCHAR(40) NOT NULL UNIQUE,
    name       VARCHAR(80) NOT NULL,
    is_system  BOOLEAN     NOT NULL DEFAULT FALSE,
    status     VARCHAR(10) NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_roles_status CHECK (status IN ('ACTIVE','INACTIVE')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE permissions (
    id               UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    code             VARCHAR(60)  NOT NULL UNIQUE,
    description      VARCHAR(200) NOT NULL,
    super_admin_only BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE role_permissions (
    role_id       UUID        NOT NULL REFERENCES roles (id),
    permission_id UUID        NOT NULL REFERENCES permissions (id),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (role_id, permission_id)
);
CREATE INDEX idx_role_permissions_perm ON role_permissions (permission_id);

CREATE TABLE user_roles (
    id          UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID        NOT NULL,
    role_id     UUID        NOT NULL REFERENCES roles (id),
    assigned_by UUID        NOT NULL,
    approved_by UUID,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at  TIMESTAMPTZ
);
CREATE UNIQUE INDEX uq_user_roles_active ON user_roles (user_id, role_id) WHERE revoked_at IS NULL;
CREATE INDEX idx_user_roles_user ON user_roles (user_id) WHERE revoked_at IS NULL;

CREATE TABLE access_policies (
    id            UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    code          VARCHAR(60) NOT NULL UNIQUE,
    permission_id UUID        NOT NULL REFERENCES permissions (id),
    effect        VARCHAR(5)  NOT NULL CONSTRAINT chk_policy_effect CHECK (effect IN ('ALLOW','DENY')),
    condition     JSONB       NOT NULL,
    priority      INTEGER     NOT NULL DEFAULT 100,
    status        VARCHAR(10) NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_policy_status CHECK (status IN ('ACTIVE','INACTIVE')),
    version       INTEGER     NOT NULL DEFAULT 1,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_policies_permission ON access_policies (permission_id, status);

CREATE TABLE permission_audit_logs (
    id             UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    actor_user_id  UUID        NOT NULL,
    change_type    VARCHAR(40) NOT NULL,
    role_id        UUID        REFERENCES roles (id),
    permission_id  UUID        REFERENCES permissions (id),
    target_user_id UUID,
    before_value   JSONB,
    after_value    JSONB,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_perm_audit_created ON permission_audit_logs (created_at DESC);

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
