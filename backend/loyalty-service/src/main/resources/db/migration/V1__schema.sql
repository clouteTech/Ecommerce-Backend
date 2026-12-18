-- loyalty_db (PDF sheet 2: loyalty_accounts, loyalty_transactions) plus the reward catalogue and redemptions. Added (not approved).
-- user_id is a LOGICAL reference to identity_db.users.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE loyalty_accounts (
    id              UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID         NOT NULL UNIQUE,
    points_balance  INTEGER      NOT NULL DEFAULT 0 CONSTRAINT chk_la_balance CHECK (points_balance >= 0),
    lifetime_points INTEGER      NOT NULL DEFAULT 0 CONSTRAINT chk_la_lifetime CHECK (lifetime_points >= 0),
    status          VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_la_status CHECK (status IN ('ACTIVE','SUSPENDED')),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE loyalty_transactions (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    account_id   UUID         NOT NULL REFERENCES loyalty_accounts (id),
    type         VARCHAR(8)   NOT NULL CONSTRAINT chk_lt_type CHECK (type IN ('EARN','REDEEM','EXPIRE','REVERSE','ADJUST')),
    points       INTEGER      NOT NULL CONSTRAINT chk_lt_points CHECK (points <> 0),      -- signed: negative for redeem/expire/reverse
    remaining    INTEGER      NOT NULL DEFAULT 0 CONSTRAINT chk_lt_remaining CHECK (remaining >= 0),  -- unspent part of an EARN (first-in-first-out spending and expiry)
    status       VARCHAR(10)  NOT NULL CONSTRAINT chk_lt_status CHECK (status IN ('PENDING','POSTED','CANCELLED')),
    reference    VARCHAR(80)  NOT NULL,                                                   -- e.g. ORDER:ORD-..., REFUND:<id>, REDEEM:<idempotency key>
    order_number VARCHAR(30),
    eligible_at  TIMESTAMPTZ,
    expires_at   TIMESTAMPTZ,
    note         VARCHAR(200),
    created_by   VARCHAR(40),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    posted_at    TIMESTAMPTZ,
    CONSTRAINT uq_loyalty_reference UNIQUE (type, reference)                              -- a point transaction can never be created twice
);
CREATE INDEX idx_lt_account ON loyalty_transactions (account_id, created_at DESC);
CREATE INDEX idx_lt_pending ON loyalty_transactions (eligible_at) WHERE status = 'PENDING';
CREATE INDEX idx_lt_expiry  ON loyalty_transactions (expires_at) WHERE type = 'EARN' AND status = 'POSTED' AND remaining > 0;

CREATE TABLE loyalty_rewards (
    id          UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    name        VARCHAR(80)   NOT NULL,
    description VARCHAR(200),
    points_cost INTEGER       NOT NULL CONSTRAINT chk_lr_cost CHECK (points_cost > 0),
    reward_type VARCHAR(12)   NOT NULL DEFAULT 'COUPON_FIXED' CONSTRAINT chk_lr_type CHECK (reward_type IN ('COUPON_FIXED')),
    value       NUMERIC(12,2) NOT NULL CONSTRAINT chk_lr_value CHECK (value > 0),
    valid_days  INTEGER       NOT NULL DEFAULT 30 CONSTRAINT chk_lr_days CHECK (valid_days BETWEEN 1 AND 365),
    status      VARCHAR(10)   NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_lr_status CHECK (status IN ('ACTIVE','INACTIVE')),
    created_by  VARCHAR(40)   NOT NULL DEFAULT 'system',
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now()
);

CREATE TABLE loyalty_redemptions (
    id             UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    account_id     UUID         NOT NULL REFERENCES loyalty_accounts (id),
    reward_id      UUID         NOT NULL REFERENCES loyalty_rewards (id),
    transaction_id UUID         NOT NULL REFERENCES loyalty_transactions (id),
    points         INTEGER      NOT NULL,
    coupon_code    VARCHAR(30)  NOT NULL UNIQUE,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE processed_events (
    event_id     UUID        PRIMARY KEY,
    event_type   VARCHAR(60) NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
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

INSERT INTO loyalty_rewards (name, description, points_cost, value, valid_days, created_by) VALUES
 ('Rs 50 off',  'A single-use coupon worth Rs 50 on orders of Rs 200 or more',   500,  50.00, 30, 'seed'),
 ('Rs 100 off', 'A single-use coupon worth Rs 100 on orders of Rs 400 or more', 1000, 100.00, 30, 'seed'),
 ('Rs 250 off', 'A single-use coupon worth Rs 250 on orders of Rs 1000 or more', 2500, 250.00, 60, 'seed');
