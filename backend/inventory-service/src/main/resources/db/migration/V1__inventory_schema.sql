-- inventory_db: inventory_items 9, inventory_movements 6, inventory_reservations 7 + standard outbox_events.
-- The approved inventory gives counts only; column names are inferred (see docs/db/inventory_db.md).
-- seller_id / product_id / order_ref are LOGICAL references to other services. A warehouse is a code on the item (no approved warehouse table).
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE inventory_items (
    id                  UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    seller_id           UUID         NOT NULL,
    product_id          VARCHAR(40)  NOT NULL,
    sku                 VARCHAR(40)  NOT NULL,
    warehouse_code      VARCHAR(30)  NOT NULL DEFAULT 'MAIN',
    quantity_on_hand    INTEGER      NOT NULL DEFAULT 0 CONSTRAINT chk_on_hand CHECK (quantity_on_hand >= 0),
    quantity_reserved   INTEGER      NOT NULL DEFAULT 0 CONSTRAINT chk_reserved CHECK (quantity_reserved >= 0),
    low_stock_threshold INTEGER      NOT NULL DEFAULT 5 CONSTRAINT chk_threshold CHECK (low_stock_threshold >= 0),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_reserved_le_on_hand CHECK (quantity_reserved <= quantity_on_hand),
    CONSTRAINT uq_item_sku_wh UNIQUE (sku, warehouse_code)
);
CREATE INDEX idx_items_seller ON inventory_items (seller_id);
CREATE INDEX idx_items_sku ON inventory_items (sku);

CREATE TABLE inventory_movements (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    item_id       UUID         NOT NULL REFERENCES inventory_items (id),
    movement_type VARCHAR(15)  NOT NULL CONSTRAINT chk_movement CHECK (movement_type IN ('RECEIPT','ADJUSTMENT','RESERVE','RELEASE','SHIPMENT','RETURN')),
    quantity      INTEGER      NOT NULL CONSTRAINT chk_move_qty CHECK (quantity <> 0),
    reference     VARCHAR(120) NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_movements_item ON inventory_movements (item_id, created_at DESC);

CREATE TABLE inventory_reservations (
    id         UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    item_id    UUID         NOT NULL REFERENCES inventory_items (id),
    order_ref  VARCHAR(60)  NOT NULL,
    quantity   INTEGER      NOT NULL CONSTRAINT chk_res_qty CHECK (quantity > 0),
    status     VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_res_status CHECK (status IN ('ACTIVE','COMMITTED','RELEASED','EXPIRED')),
    expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_reservation UNIQUE (order_ref, item_id)
);
CREATE INDEX idx_res_order ON inventory_reservations (order_ref);
CREATE INDEX idx_res_expiry ON inventory_reservations (expires_at) WHERE status = 'ACTIVE' AND expires_at IS NOT NULL;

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
