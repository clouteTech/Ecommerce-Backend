-- shipping_db. Approved: shipments 8, shipment_items 6, shipment_tracking_events 5, delivery_attempts 5 (names inferred from counts).
-- Added (not approved): carriers (carrier configuration), extra columns marked "added", outbox_events.
-- order_id / fulfilment_id / seller_id / order_item_id are LOGICAL references to order_db / seller_management_db.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE carriers (
    id         UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    code       VARCHAR(20)   NOT NULL UNIQUE,
    name       VARCHAR(80)   NOT NULL,
    tracking_prefix VARCHAR(6) NOT NULL,
    est_days   INTEGER       NOT NULL DEFAULT 4 CONSTRAINT chk_carrier_days CHECK (est_days BETWEEN 1 AND 30),
    active     BOOLEAN       NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now()
);

CREATE TABLE shipments (
    id              UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    fulfilment_id   UUID          NOT NULL,
    order_id        UUID          NOT NULL,
    seller_id       VARCHAR(40)   NOT NULL,
    carrier         VARCHAR(20)   NOT NULL REFERENCES carriers (code),
    tracking_number VARCHAR(40)   NOT NULL UNIQUE,
    status          VARCHAR(20)   NOT NULL DEFAULT 'CREATED' CONSTRAINT chk_ship_status CHECK (status IN ('CREATED','PICKED_UP','IN_TRANSIT','OUT_FOR_DELIVERY','DELIVERED','FAILED_ATTEMPT','RETURNED_TO_SELLER')),
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),   -- added
    shipping_cost   NUMERIC(12,2) NOT NULL DEFAULT 0,       -- added: the shipping fee the customer paid for this seller's parcel
    estimated_delivery DATE,                                 -- added
    delivered_at    TIMESTAMPTZ,                             -- added
    order_number    VARCHAR(30)   NOT NULL,                  -- added (display)
    version         INTEGER       NOT NULL DEFAULT 0         -- added
);
CREATE UNIQUE INDEX uq_one_shipment_per_fulfilment ON shipments (fulfilment_id);
CREATE INDEX idx_shipments_seller ON shipments (seller_id, status);
CREATE INDEX idx_shipments_order ON shipments (order_id);

CREATE TABLE shipment_items (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    shipment_id   UUID         NOT NULL REFERENCES shipments (id),
    order_item_id UUID         NOT NULL,
    sku           VARCHAR(40)  NOT NULL,
    title         VARCHAR(200) NOT NULL,
    quantity      INTEGER      NOT NULL CONSTRAINT chk_si_qty CHECK (quantity > 0)
);

CREATE TABLE shipment_tracking_events (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    shipment_id UUID         NOT NULL REFERENCES shipments (id),
    status      VARCHAR(20)  NOT NULL,
    note        VARCHAR(200) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    location    VARCHAR(80)                                   -- added
);
CREATE INDEX idx_tracking_shipment ON shipment_tracking_events (shipment_id, created_at);

CREATE TABLE delivery_attempts (
    id          UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    shipment_id UUID        NOT NULL REFERENCES shipments (id),
    attempt_no  INTEGER     NOT NULL CONSTRAINT chk_attempt_no CHECK (attempt_no > 0),
    outcome     VARCHAR(10) NOT NULL CONSTRAINT chk_outcome CHECK (outcome IN ('DELIVERED','FAILED')),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    note        VARCHAR(200),                                  -- added
    CONSTRAINT uq_attempt UNIQUE (shipment_id, attempt_no)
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
