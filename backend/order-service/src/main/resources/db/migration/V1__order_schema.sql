-- order_db. Approved: orders 9, order_items 8, order_addresses 6, seller_fulfilment_orders 6, seller_fulfilment_items 4 (names inferred from counts).
-- Added (not approved; see docs/db/order_db.md): extra columns marked "added", table order_status_history, outbox_events.
-- user_id / seller_id / product_id / sku / checkout_id / payment_id are LOGICAL references to other services.
CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE SEQUENCE order_number_seq START WITH 1001;

CREATE TABLE orders (
    id             UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    order_number   VARCHAR(30)   NOT NULL UNIQUE,
    user_id        UUID          NOT NULL,
    status         VARCHAR(20)   NOT NULL CONSTRAINT chk_order_status CHECK (status IN ('PENDING_PAYMENT','CONFIRMED','PROCESSING','SHIPPED','DELIVERED','CANCELLED','RETURNED')),
    subtotal       NUMERIC(12,2) NOT NULL CONSTRAINT chk_o_sub CHECK (subtotal >= 0),
    discount_total NUMERIC(12,2) NOT NULL DEFAULT 0 CONSTRAINT chk_o_disc CHECK (discount_total >= 0),
    shipping_total NUMERIC(12,2) NOT NULL DEFAULT 0 CONSTRAINT chk_o_ship CHECK (shipping_total >= 0),
    total          NUMERIC(12,2) NOT NULL CONSTRAINT chk_o_total CHECK (total >= 0),
    created_at     TIMESTAMPTZ   NOT NULL DEFAULT now(),
    tax_total      NUMERIC(12,2) NOT NULL DEFAULT 0,                 -- added: GST component included in the total
    coupon_code    VARCHAR(30),                                       -- added
    checkout_id    UUID          NOT NULL UNIQUE,                     -- added: makes order creation idempotent per checkout
    payment_method VARCHAR(10)   NOT NULL CONSTRAINT chk_o_method CHECK (payment_method IN ('ONLINE','COD')), -- added
    payment_status VARCHAR(12)   NOT NULL DEFAULT 'PENDING' CONSTRAINT chk_o_pay CHECK (payment_status IN ('PENDING','PAID','FAILED','REFUNDED','COD_DUE')), -- added
    cancel_reason  VARCHAR(300),                                      -- added
    updated_at     TIMESTAMPTZ   NOT NULL DEFAULT now(),              -- added
    version        INTEGER       NOT NULL DEFAULT 0                   -- added
);
CREATE INDEX idx_orders_user ON orders (user_id, created_at DESC);
CREATE INDEX idx_orders_status ON orders (status, created_at DESC);

CREATE TABLE order_items (
    id         UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id   UUID          NOT NULL REFERENCES orders (id),
    sku        VARCHAR(40)   NOT NULL,
    product_id VARCHAR(40)   NOT NULL,
    seller_id  VARCHAR(40)   NOT NULL,
    title      VARCHAR(200)  NOT NULL,
    quantity   INTEGER       NOT NULL CONSTRAINT chk_oi_qty CHECK (quantity > 0),
    unit_price NUMERIC(12,2) NOT NULL CONSTRAINT chk_oi_price CHECK (unit_price > 0),
    line_total      NUMERIC(12,2) NOT NULL,                           -- added: after promotions and coupon share
    discount_amount NUMERIC(12,2) NOT NULL DEFAULT 0,                 -- added: promotion + coupon share for the line
    tax_amount      NUMERIC(12,2) NOT NULL DEFAULT 0,                 -- added
    image_id        VARCHAR(60)                                        -- added
);
CREATE INDEX idx_order_items_order ON order_items (order_id);
CREATE INDEX idx_order_items_seller ON order_items (seller_id);

CREATE TABLE order_addresses (
    id             UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id       UUID         NOT NULL UNIQUE REFERENCES orders (id),
    recipient_name VARCHAR(120) NOT NULL,
    phone          VARCHAR(16)  NOT NULL,
    line1          VARCHAR(150) NOT NULL,
    postal_code    VARCHAR(6)   NOT NULL,
    line2          VARCHAR(150),                                      -- added
    city           VARCHAR(80)  NOT NULL,                             -- added
    state          VARCHAR(60)  NOT NULL,                             -- added
    country        VARCHAR(2)   NOT NULL DEFAULT 'IN'                 -- added
);

CREATE TABLE seller_fulfilment_orders (
    id           UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id     UUID          NOT NULL REFERENCES orders (id),
    seller_id    VARCHAR(40)   NOT NULL,
    status       VARCHAR(12)   NOT NULL DEFAULT 'PENDING' CONSTRAINT chk_f_status CHECK (status IN ('PENDING','PROCESSING','PACKED','SHIPPED','DELIVERED','CANCELLED')),
    shipping_fee NUMERIC(12,2) NOT NULL DEFAULT 0,
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    subtotal     NUMERIC(12,2) NOT NULL,                              -- added: seller's goods value after discounts
    updated_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),                -- added
    CONSTRAINT uq_fulfilment_seller UNIQUE (order_id, seller_id)
);
CREATE INDEX idx_fulfilment_seller ON seller_fulfilment_orders (seller_id, status, created_at DESC);

CREATE TABLE seller_fulfilment_items (
    id            UUID    PRIMARY KEY DEFAULT gen_random_uuid(),
    fulfilment_id UUID    NOT NULL REFERENCES seller_fulfilment_orders (id),
    order_item_id UUID    NOT NULL REFERENCES order_items (id),
    quantity      INTEGER NOT NULL CONSTRAINT chk_fi_qty CHECK (quantity > 0)
);

-- added: tracking/audit trail shown to the customer and admins
CREATE TABLE order_status_history (
    id         UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id   UUID         NOT NULL REFERENCES orders (id),
    from_status VARCHAR(20),
    to_status  VARCHAR(20)  NOT NULL,
    reason     VARCHAR(300) NOT NULL,
    actor      VARCHAR(60)  NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_order_history ON order_status_history (order_id, created_at);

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
