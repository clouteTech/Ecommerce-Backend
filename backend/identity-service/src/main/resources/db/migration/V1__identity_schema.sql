-- identity_db : exactly the 7 approved tables (field counts: 11,5,8,8,9,6,5) + standard outbox_events.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE users (
    id                 UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    username           VARCHAR(100) NOT NULL UNIQUE,
    email              VARCHAR(255) NOT NULL UNIQUE,
    phone              VARCHAR(16)  UNIQUE,
    user_type          VARCHAR(20)  NOT NULL
        CONSTRAINT chk_users_type CHECK (user_type IN ('SUPER_ADMIN','ADMIN','SELLER','CUSTOMER')),
    status             VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE'
        CONSTRAINT chk_users_status CHECK (status IN ('PENDING_VERIFICATION','ACTIVE','LOCKED','SUSPENDED','DELETED')),
    failed_login_count INTEGER      NOT NULL DEFAULT 0,
    locked_until       TIMESTAMPTZ,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    deleted_at         TIMESTAMPTZ
);
CREATE INDEX idx_users_type_status ON users (user_type, status);

CREATE TABLE user_credentials (
    user_id       UUID         PRIMARY KEY REFERENCES users (id),
    password_hash VARCHAR(255) NOT NULL,
    algorithm     VARCHAR(20)  NOT NULL DEFAULT 'ARGON2ID',
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE user_mfa_settings (
    user_id           UUID         PRIMARY KEY REFERENCES users (id),
    method            VARCHAR(10)  NOT NULL DEFAULT 'TOTP',
    secret_ciphertext TEXT         NOT NULL,
    key_ref           VARCHAR(100) NOT NULL,
    enabled           BOOLEAN      NOT NULL DEFAULT FALSE,
    last_used_step    BIGINT,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE mfa_challenges (
    id         UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id    UUID        NOT NULL REFERENCES users (id),
    purpose    VARCHAR(20) NOT NULL CONSTRAINT chk_mfa_purpose CHECK (purpose IN ('LOGIN','REGISTRATION','PASSWORD_RESET')),
    attempts   INTEGER     NOT NULL DEFAULT 0,
    status     VARCHAR(10) NOT NULL DEFAULT 'PENDING' CONSTRAINT chk_mfa_status CHECK (status IN ('PENDING','VERIFIED','FAILED','EXPIRED')),
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_mfa_challenges_user ON mfa_challenges (user_id, status);

CREATE TABLE user_sessions (
    id                  UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             UUID        NOT NULL REFERENCES users (id),
    refresh_token_hash  VARCHAR(64) NOT NULL UNIQUE,
    previous_token_hash VARCHAR(64),
    mfa_verified_at     TIMESTAMPTZ NOT NULL,
    expires_at          TIMESTAMPTZ NOT NULL,
    revoked_at          TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_user_sessions_user ON user_sessions (user_id) WHERE revoked_at IS NULL;
CREATE INDEX idx_user_sessions_prev ON user_sessions (previous_token_hash) WHERE previous_token_hash IS NOT NULL;

CREATE TABLE login_attempts (
    id         UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id    UUID        REFERENCES users (id),
    email_hash VARCHAR(64) NOT NULL,
    ip_hash    VARCHAR(64),
    outcome    VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_login_attempts_email ON login_attempts (email_hash, created_at DESC);

CREATE TABLE account_security_events (
    id         UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id    UUID        NOT NULL REFERENCES users (id),
    event_type VARCHAR(40) NOT NULL,
    severity   VARCHAR(10) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_security_events_user ON account_security_events (user_id, created_at DESC);

-- Standard transactional-outbox table (same shape in every publishing database).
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
