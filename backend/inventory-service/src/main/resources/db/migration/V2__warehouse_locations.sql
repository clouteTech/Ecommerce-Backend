-- inventory_db V2: physical location of each warehouse, used by shipping-service for nearest-warehouse selection and delivery estimates.
-- warehouse_locations did not exist before this migration: a warehouse was only a code on inventory_items (default 'MAIN').
-- Existing inventory_items / inventory_reservations / inventory_movements rows are NOT modified.
--
-- Location columns are nullable on purpose: every code already used in inventory_items is registered here as PENDING_LOCATION,
-- because no verified address exists for it yet. A warehouse takes part in delivery estimates only once it is ACTIVE, and the
-- database refuses ACTIVE without a full address and a valid 6-digit pincode (chk_wh_active_has_location).
-- latitude/longitude are optional: when absent, shipping-service uses the centroid of the warehouse pincode from its pincode directory.
--
-- No foreign key from inventory_items.warehouse_code: receiving stock into a new code must keep working; the service registers
-- unknown codes here as PENDING_LOCATION instead.
--
-- Rollback (manual; Flyway Community has no undo):
--   DROP TABLE IF EXISTS warehouse_locations;
--   DELETE FROM flyway_schema_history WHERE version = '2';

CREATE TABLE warehouse_locations (
    warehouse_id    UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    warehouse_code  VARCHAR(30)   NOT NULL,
    warehouse_name  VARCHAR(120),
    address         VARCHAR(300),
    city            VARCHAR(80),
    state           VARCHAR(60),
    country         VARCHAR(2)    NOT NULL DEFAULT 'IN' CONSTRAINT chk_wh_country CHECK (country = 'IN'),
    pincode         VARCHAR(6)    CONSTRAINT chk_wh_pincode CHECK (pincode ~ '^[1-9][0-9]{5}$'),
    latitude        NUMERIC(9,6)  CONSTRAINT chk_wh_lat CHECK (latitude BETWEEN 6.0 AND 37.5),     -- India's mainland + islands bounding box
    longitude       NUMERIC(9,6)  CONSTRAINT chk_wh_lon CHECK (longitude BETWEEN 68.0 AND 97.5),
    processing_days INTEGER       NOT NULL DEFAULT 1 CONSTRAINT chk_wh_processing CHECK (processing_days BETWEEN 0 AND 10),
    cutoff_time     TIME          NOT NULL DEFAULT '14:00',                                         -- orders after this (IST) start processing the next business day
    active_status   VARCHAR(20)   NOT NULL DEFAULT 'PENDING_LOCATION'
                                  CONSTRAINT chk_wh_status CHECK (active_status IN ('ACTIVE', 'INACTIVE', 'PENDING_LOCATION')),
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    version         INTEGER       NOT NULL DEFAULT 0,
    CONSTRAINT uq_warehouse_code UNIQUE (warehouse_code),
    CONSTRAINT chk_wh_lat_lon_pair CHECK ((latitude IS NULL) = (longitude IS NULL)),
    CONSTRAINT chk_wh_active_has_location CHECK (active_status <> 'ACTIVE'
        OR (warehouse_name IS NOT NULL AND address IS NOT NULL AND city IS NOT NULL AND state IS NOT NULL AND pincode IS NOT NULL))
);
CREATE INDEX idx_wh_status ON warehouse_locations (active_status);
CREATE INDEX idx_wh_pincode ON warehouse_locations (pincode);
-- fulfilment-option lookups read stock by product
CREATE INDEX IF NOT EXISTS idx_items_product ON inventory_items (product_id);

-- Register every warehouse code already in use (today: MAIN, WH-DEL-01, WH-MUM-01). No address is invented here.
INSERT INTO warehouse_locations (warehouse_code)
SELECT DISTINCT warehouse_code FROM inventory_items
ON CONFLICT (warehouse_code) DO NOTHING;
