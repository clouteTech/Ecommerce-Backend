-- analytics_db: read models built from events (daily platform metrics, customer activity) and pulled facts (delivered order items).
-- PDF sheet 2 lists daily_platform_metrics, seller/product/customer views and processed_events. Added (not approved).
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE daily_platform_metrics (
    metric_date        DATE          PRIMARY KEY,
    orders_placed      INTEGER       NOT NULL DEFAULT 0 CONSTRAINT chk_dpm_placed CHECK (orders_placed >= 0),
    orders_paid        INTEGER       NOT NULL DEFAULT 0,
    orders_cancelled   INTEGER       NOT NULL DEFAULT 0,
    orders_delivered   INTEGER       NOT NULL DEFAULT 0,
    revenue            NUMERIC(14,2) NOT NULL DEFAULT 0,       -- online payments confirmed + cash collected on delivery
    refunds            NUMERIC(14,2) NOT NULL DEFAULT 0,
    returns_requested  INTEGER       NOT NULL DEFAULT 0,
    tickets_opened     INTEGER       NOT NULL DEFAULT 0,
    loyalty_points_earned INTEGER    NOT NULL DEFAULT 0,
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT now()
);

CREATE TABLE customer_daily_activity (
    user_id       UUID          NOT NULL,
    activity_date DATE          NOT NULL,
    orders        INTEGER       NOT NULL DEFAULT 0,
    spend         NUMERIC(14,2) NOT NULL DEFAULT 0,
    PRIMARY KEY (user_id, activity_date)
);
CREATE INDEX idx_cda_date ON customer_daily_activity (activity_date);

CREATE TABLE order_item_facts (
    order_item_id UUID          PRIMARY KEY,
    order_number  VARCHAR(30)   NOT NULL,
    delivered_on  DATE          NOT NULL,
    seller_id     VARCHAR(40)   NOT NULL,
    sku           VARCHAR(40)   NOT NULL,
    quantity      INTEGER       NOT NULL,
    line_total    NUMERIC(12,2) NOT NULL
);
CREATE INDEX idx_oif_date ON order_item_facts (delivered_on);
CREATE INDEX idx_oif_seller ON order_item_facts (seller_id, delivered_on);
CREATE INDEX idx_oif_sku ON order_item_facts (sku, delivered_on);

CREATE TABLE analytics_cursors (
    name      VARCHAR(40)  PRIMARY KEY,
    cursor_at TIMESTAMPTZ  NOT NULL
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
