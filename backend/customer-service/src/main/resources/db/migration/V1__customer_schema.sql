-- customer_db. Approved: customer_profiles 6, customer_addresses 8 (names inferred from the counts; see docs/db/customer_db.md).
-- NOT approved, added for Customer/Wishlist requirements: customer_preferences, wishlist_items, customer_activity_log (+ extra technical columns noted in the docs).
-- user_id is a LOGICAL reference to identity_db.users.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE customer_profiles (
    id         UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id    UUID         NOT NULL UNIQUE,
    full_name  VARCHAR(120) NOT NULL,
    phone      VARCHAR(16),
    status     VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_customer_status CHECK (status IN ('ACTIVE','SUSPENDED','CLOSED')),
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT now()          -- added (technical)
);

CREATE TABLE customer_addresses (
    id             UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    customer_id    UUID         NOT NULL REFERENCES customer_profiles (id),
    recipient_name VARCHAR(120) NOT NULL,
    phone          VARCHAR(16)  NOT NULL,
    line1          VARCHAR(150) NOT NULL,
    city           VARCHAR(80)  NOT NULL,
    postal_code    VARCHAR(6)   NOT NULL CONSTRAINT chk_postal CHECK (postal_code ~ '^[1-9][0-9]{5}$'),
    is_default     BOOLEAN      NOT NULL DEFAULT false,
    label          VARCHAR(30)  NOT NULL DEFAULT 'Home',    -- added
    line2          VARCHAR(150),                             -- added
    state          VARCHAR(60)  NOT NULL,                    -- added
    country        VARCHAR(2)   NOT NULL DEFAULT 'IN',       -- added
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),      -- added
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),      -- added
    deleted_at     TIMESTAMPTZ                               -- added (soft delete: past orders keep their address copy, but history stays)
);
CREATE INDEX idx_addresses_customer ON customer_addresses (customer_id) WHERE deleted_at IS NULL;
CREATE UNIQUE INDEX uq_one_default_address ON customer_addresses (customer_id) WHERE is_default AND deleted_at IS NULL;

CREATE TABLE customer_preferences (
    customer_id     UUID        PRIMARY KEY REFERENCES customer_profiles (id),
    marketing_email BOOLEAN     NOT NULL DEFAULT false,
    order_updates   BOOLEAN     NOT NULL DEFAULT true,
    price_alerts    BOOLEAN     NOT NULL DEFAULT false,
    language        VARCHAR(5)  NOT NULL DEFAULT 'en',
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE wishlist_items (
    id          UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    customer_id UUID        NOT NULL REFERENCES customer_profiles (id),
    product_id  VARCHAR(40) NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_wishlist UNIQUE (customer_id, product_id)
);

CREATE TABLE customer_activity_log (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    customer_id   UUID         NOT NULL REFERENCES customer_profiles (id),
    action        VARCHAR(40)  NOT NULL,
    detail        VARCHAR(300) NOT NULL,
    actor_user_id UUID         NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_activity_customer ON customer_activity_log (customer_id, created_at DESC);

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
