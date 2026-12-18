-- admin_management_db : the 7 approved tables (admin_profiles 10, admin_invitations 8, admin_status_history 7,
-- admin_assignments 8, admin_operations 9, seller_approvals 7, product_moderation 8) + standard outbox_events.
-- user_id, seller_id, product_id, scope_value are LOGICAL references to other services (no cross-database FK).
CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE SEQUENCE admin_code_seq START WITH 2 INCREMENT BY 1;

CREATE TABLE admin_profiles (
    id                  UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_code          VARCHAR(20)  NOT NULL UNIQUE,
    user_id             UUID         UNIQUE,
    full_name           VARCHAR(120) NOT NULL,
    status              VARCHAR(10)  NOT NULL DEFAULT 'PENDING' CONSTRAINT chk_admin_status CHECK (status IN ('PENDING','INVITED','ACTIVE','SUSPENDED')),
    created_by_admin_id UUID         REFERENCES admin_profiles (id),
    version             INTEGER      NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    deleted_at          TIMESTAMPTZ
);
CREATE INDEX idx_admin_profiles_status ON admin_profiles (status) WHERE deleted_at IS NULL;

CREATE TABLE admin_invitations (
    id          UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_id    UUID        NOT NULL REFERENCES admin_profiles (id),
    token_hash  VARCHAR(64) NOT NULL UNIQUE,
    status      VARCHAR(10) NOT NULL DEFAULT 'PENDING' CONSTRAINT chk_invite_status CHECK (status IN ('PENDING','ACCEPTED','EXPIRED','REVOKED')),
    expires_at  TIMESTAMPTZ NOT NULL,
    accepted_at TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_invite_one_pending ON admin_invitations (admin_id) WHERE status = 'PENDING';

CREATE TABLE admin_status_history (
    id                  UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_id            UUID         NOT NULL REFERENCES admin_profiles (id),
    from_status         VARCHAR(10),
    to_status           VARCHAR(10)  NOT NULL,
    reason              VARCHAR(300) NOT NULL,
    changed_by_admin_id UUID         NOT NULL REFERENCES admin_profiles (id),
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_status_history_admin ON admin_status_history (admin_id, created_at DESC);

CREATE TABLE admin_assignments (
    id                   UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_id             UUID        NOT NULL REFERENCES admin_profiles (id),
    scope_type           VARCHAR(30) NOT NULL,
    scope_value          UUID        NOT NULL,
    assigned_by_admin_id UUID        NOT NULL REFERENCES admin_profiles (id),
    revoked_at           TIMESTAMPTZ,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_admin_scope_active ON admin_assignments (admin_id, scope_type, scope_value) WHERE revoked_at IS NULL;

CREATE TABLE admin_operations (
    id              UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    idempotency_key VARCHAR(80)  NOT NULL UNIQUE,
    operation       VARCHAR(30)  NOT NULL,
    admin_id        UUID         REFERENCES admin_profiles (id),
    step            VARCHAR(40)  NOT NULL,
    state           VARCHAR(12)  NOT NULL CONSTRAINT chk_op_state CHECK (state IN ('IN_PROGRESS','COMPLETED','FAILED')),
    retry_count     INTEGER      NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE seller_approvals (
    id         UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    seller_id  UUID         NOT NULL,
    admin_id   UUID         NOT NULL REFERENCES admin_profiles (id),
    decision   VARCHAR(10)  NOT NULL CONSTRAINT chk_decision CHECK (decision IN ('APPROVED','REJECTED','RESUBMIT')),
    remarks    VARCHAR(300),
    decided_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_seller_approvals_seller ON seller_approvals (seller_id, decided_at DESC);

CREATE TABLE product_moderation (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    product_id  UUID         NOT NULL,
    seller_id   UUID         NOT NULL,
    admin_id    UUID         REFERENCES admin_profiles (id),
    status      VARCHAR(10)  NOT NULL CONSTRAINT chk_moderation_status CHECK (status IN ('PENDING','APPROVED','REJECTED')),
    remarks     VARCHAR(300),
    reviewed_at TIMESTAMPTZ,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_moderation_product ON product_moderation (product_id);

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