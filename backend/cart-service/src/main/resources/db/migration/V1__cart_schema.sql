-- cart_db. Approved: carts 6, cart_items 7 (names inferred from the counts). Added (not approved): carts.updated_at, cart_items.updated_at, checkout_sessions, outbox_events.
-- user_id / seller_id / product_id / address_id are LOGICAL references to other services.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE carts (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID         NOT NULL,
    status      VARCHAR(12)  NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_cart_status CHECK (status IN ('ACTIVE','CHECKED_OUT','EXPIRED')),
    coupon_code VARCHAR(30),
    expires_at  TIMESTAMPTZ  NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version     INTEGER      NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uq_one_active_cart ON carts (user_id) WHERE status = 'ACTIVE';

CREATE TABLE cart_items (
    id           UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    cart_id      UUID          NOT NULL REFERENCES carts (id) ON DELETE CASCADE,
    sku          VARCHAR(40)   NOT NULL,
    product_id   VARCHAR(40)   NOT NULL,
    seller_id    VARCHAR(40)   NOT NULL,
    quantity     INTEGER       NOT NULL CONSTRAINT chk_item_qty CHECK (quantity BETWEEN 1 AND 100),
    price_at_add NUMERIC(12,2) NOT NULL CONSTRAINT chk_item_price CHECK (price_at_add > 0),
    updated_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_cart_sku UNIQUE (cart_id, sku)
);

-- Added: one row per checkout attempt. snapshot = the backend-priced lines, address copy and totals at that moment.
CREATE TABLE checkout_sessions (
    id              UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    cart_id         UUID          NOT NULL REFERENCES carts (id),
    user_id         UUID          NOT NULL,
    order_ref       VARCHAR(40)   NOT NULL UNIQUE,
    idempotency_key VARCHAR(80)   NOT NULL,
    status          VARCHAR(12)   NOT NULL DEFAULT 'OPEN' CONSTRAINT chk_checkout_status CHECK (status IN ('OPEN','COMPLETED','EXPIRED','CANCELLED')),
    total           NUMERIC(12,2) NOT NULL CONSTRAINT chk_checkout_total CHECK (total >= 0),
    snapshot        JSONB         NOT NULL,
    expires_at      TIMESTAMPTZ   NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_checkout_idem UNIQUE (user_id, idempotency_key)
);
CREATE UNIQUE INDEX uq_one_open_checkout ON checkout_sessions (cart_id) WHERE status = 'OPEN';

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
