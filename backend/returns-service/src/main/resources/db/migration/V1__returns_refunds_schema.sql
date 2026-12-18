-- returns_refunds_db. Approved: returns 8, return_items 5, refunds 7 (names inferred from counts).
-- Added (not approved): extra columns marked "added", return_status_history, outbox_events.
-- order_id / order_item_id / user_id / seller_id are LOGICAL references to other services.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE returns (
    id         UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id   UUID         NOT NULL,
    user_id    UUID         NOT NULL,
    seller_id  VARCHAR(40)  NOT NULL,
    status     VARCHAR(16)  NOT NULL DEFAULT 'REQUESTED' CONSTRAINT chk_return_status CHECK (status IN ('REQUESTED','APPROVED','REJECTED','RECEIVED','REFUND_PENDING','REFUNDED','CLOSED','CANCELLED')),
    reason     VARCHAR(30)  NOT NULL CONSTRAINT chk_reason CHECK (reason IN ('DEFECTIVE','WRONG_ITEM','NOT_AS_DESCRIBED','DAMAGED_IN_TRANSIT','NO_LONGER_NEEDED','OTHER')),
    comments   VARCHAR(500),
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT now(),     -- added
    decision_note VARCHAR(300),                          -- added
    refund_amount NUMERIC(12,2),                         -- added
    order_number VARCHAR(30) NOT NULL,                   -- added
    restock    BOOLEAN      NOT NULL DEFAULT false,      -- added: goods go back on sale after inspection
    version    INTEGER      NOT NULL DEFAULT 0           -- added
);
CREATE INDEX idx_returns_user ON returns (user_id, created_at DESC);
CREATE INDEX idx_returns_seller ON returns (seller_id, status);
CREATE INDEX idx_returns_order ON returns (order_id);

CREATE TABLE return_items (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    return_id     UUID         NOT NULL REFERENCES returns (id),
    order_item_id UUID         NOT NULL,
    sku           VARCHAR(40)  NOT NULL,
    quantity      INTEGER      NOT NULL CONSTRAINT chk_ri_qty CHECK (quantity > 0),
    title         VARCHAR(200) NOT NULL,                  -- added
    refund_amount NUMERIC(12,2) NOT NULL DEFAULT 0        -- added: this item's share of the refund (net of discounts)
);
CREATE INDEX idx_return_items_oi ON return_items (order_item_id);

CREATE TABLE refunds (
    id          UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    return_id   UUID          NOT NULL UNIQUE REFERENCES returns (id),
    order_id    UUID          NOT NULL,
    amount      NUMERIC(12,2) NOT NULL CONSTRAINT chk_refund_amt CHECK (amount > 0),
    status      VARCHAR(10)   NOT NULL DEFAULT 'PENDING' CONSTRAINT chk_refund_status CHECK (status IN ('PENDING','COMPLETED','FAILED')),
    payment_ref VARCHAR(60),
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    failure_reason VARCHAR(300),                            -- added
    processed_at   TIMESTAMPTZ,                             -- added
    attempts       INTEGER NOT NULL DEFAULT 0               -- added
);
CREATE INDEX idx_refunds_status ON refunds (status, created_at DESC);

CREATE TABLE return_status_history (
    id         UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    return_id  UUID         NOT NULL REFERENCES returns (id),
    from_status VARCHAR(16),
    to_status  VARCHAR(16)  NOT NULL,
    note       VARCHAR(300) NOT NULL,
    actor      VARCHAR(60)  NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_return_history ON return_status_history (return_id, created_at);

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