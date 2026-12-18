-- shipping_db V3: pincode validation, serviceability, configurable delivery-time rules, holiday calendar and delivery-estimate snapshots.
-- All references to other services (order_ref / order_id / user_id, warehouse codes) are LOGICAL: no cross-service foreign keys.
-- Existing tables are only extended (two nullable columns on shipments); no existing row is changed.
--
-- Rollback (manual; Flyway Community has no undo). Run in this order:
--   ALTER TABLE shipments DROP COLUMN IF EXISTS delivery_estimate_id, DROP COLUMN IF EXISTS estimated_delivery_start;
--   DROP TABLE IF EXISTS delivery_estimates, delivery_holiday_calendar, delivery_estimation_rules, pincode_serviceability, pincode_directory, processed_events;
--   DELETE FROM flyway_schema_history WHERE version = '3';

-- 1. Pincode directory: the geographical dataset. Filled from the India Post All-India Pincode Directory import (admin API) and, for pincodes
--    not imported, from the configured geocoder (OpenStreetMap Nominatim) on first use. NOT_FOUND rows are a negative cache, re-checked later.
CREATE TABLE pincode_directory (
    id            UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    pincode       VARCHAR(6)    NOT NULL CONSTRAINT chk_pd_pincode CHECK (pincode ~ '^[1-9][0-9]{5}$'),
    lookup_status VARCHAR(10)   NOT NULL CONSTRAINT chk_pd_status CHECK (lookup_status IN ('FOUND', 'NOT_FOUND')),
    place_name    VARCHAR(120),
    district      VARCHAR(80),
    state         VARCHAR(60),
    latitude      NUMERIC(9,6)  CONSTRAINT chk_pd_lat CHECK (latitude BETWEEN 6.0 AND 37.5),
    longitude     NUMERIC(9,6)  CONSTRAINT chk_pd_lon CHECK (longitude BETWEEN 68.0 AND 97.5),
    source        VARCHAR(30)   NOT NULL CONSTRAINT chk_pd_source CHECK (source IN ('OSM_NOMINATIM', 'INDIA_POST_DIRECTORY', 'MANUAL')),
    fetched_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_pd_pincode UNIQUE (pincode),
    CONSTRAINT chk_pd_found_has_point CHECK (lookup_status <> 'FOUND' OR (latitude IS NOT NULL AND longitude IS NOT NULL))
);

-- 2. Serviceability: which pincodes the delivery network covers. A row matches one pincode (6 digits) or a whole sorting district (first 3 digits);
--    the exact pincode wins over its district. No matching row = not serviceable.
CREATE TABLE pincode_serviceability (
    id                      UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    pincode_prefix          VARCHAR(6)    NOT NULL CONSTRAINT chk_ps_prefix CHECK (pincode_prefix ~ '^[1-9][0-9]{2}([0-9]{3})?$'),
    serviceable             BOOLEAN       NOT NULL DEFAULT true,
    cod_available           BOOLEAN       NOT NULL DEFAULT true,
    express_available       BOOLEAN       NOT NULL DEFAULT false,
    carrier_codes           VARCHAR(200),                       -- comma-separated carriers.code that deliver here; NULL = every active carrier
    additional_transit_days INTEGER       NOT NULL DEFAULT 0 CONSTRAINT chk_ps_extra CHECK (additional_transit_days BETWEEN 0 AND 10),
    notes                   VARCHAR(200),
    updated_by              VARCHAR(40)   NOT NULL DEFAULT 'system',
    created_at              TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_ps_prefix UNIQUE (pincode_prefix)
);

-- 3. Transit-time bands by straight-line distance and shipping method. A distance d uses the active band with the smallest max_km >= d
--    (max_km NULL = no upper limit). Business days; Sundays and holidays are skipped by the calculator.
CREATE TABLE delivery_estimation_rules (
    id              UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    shipping_method VARCHAR(10)   NOT NULL CONSTRAINT chk_der_method CHECK (shipping_method IN ('STANDARD', 'EXPRESS')),
    min_km          NUMERIC(8,1)  NOT NULL CONSTRAINT chk_der_min CHECK (min_km >= 0),
    max_km          NUMERIC(8,1),
    min_days        INTEGER       NOT NULL CONSTRAINT chk_der_min_days CHECK (min_days BETWEEN 0 AND 30),
    max_days        INTEGER       NOT NULL CONSTRAINT chk_der_max_days CHECK (max_days BETWEEN 0 AND 30),
    active          BOOLEAN       NOT NULL DEFAULT true,
    updated_by      VARCHAR(40)   NOT NULL DEFAULT 'system',
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT chk_der_days_order CHECK (min_days <= max_days),
    CONSTRAINT chk_der_km_order CHECK (max_km IS NULL OR max_km > min_km)
);
CREATE UNIQUE INDEX uq_der_active_band ON delivery_estimation_rules (shipping_method, min_km) WHERE active;
CREATE INDEX idx_der_lookup ON delivery_estimation_rules (shipping_method, active, max_km);

-- 4. Non-delivery days besides Sundays. state NULL = national holiday; otherwise it applies to dispatch from / delivery into that state.
CREATE TABLE delivery_holiday_calendar (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    holiday_date DATE         NOT NULL,
    name         VARCHAR(100) NOT NULL,
    state        VARCHAR(60),
    active       BOOLEAN      NOT NULL DEFAULT true,
    created_by   VARCHAR(40)  NOT NULL DEFAULT 'system',
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_holiday_date_state ON delivery_holiday_calendar (holiday_date, COALESCE(lower(state), ''));
CREATE INDEX idx_holiday_date ON delivery_holiday_calendar (holiday_date) WHERE active;

-- 5. Delivery-estimate snapshot taken at checkout. Keyed by the checkout order reference, which becomes the order number;
--    order_id is filled when the OrderCreated event arrives. Later rule or calendar changes never alter a stored snapshot.
CREATE TABLE delivery_estimates (
    id                       UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    order_ref                VARCHAR(60)   NOT NULL,
    order_id                 UUID,
    user_id                  UUID          NOT NULL,
    status                   VARCHAR(10)   NOT NULL DEFAULT 'QUOTED' CONSTRAINT chk_de_status CHECK (status IN ('QUOTED', 'CONFIRMED', 'CANCELLED', 'EXPIRED')),
    pincode                  VARCHAR(6)    NOT NULL CONSTRAINT chk_de_pincode CHECK (pincode ~ '^[1-9][0-9]{5}$'),
    destination_state        VARCHAR(60),
    shipping_method          VARCHAR(10)   NOT NULL,
    order_placed_at          TIMESTAMPTZ   NOT NULL,
    estimated_delivery_start DATE          NOT NULL,
    estimated_delivery_end   DATE          NOT NULL,
    max_distance_km          NUMERIC(8,1)  NOT NULL,
    split_shipment           BOOLEAN       NOT NULL DEFAULT false,
    distance_basis           VARCHAR(20)   NOT NULL,
    snapshot                 JSONB         NOT NULL,
    confirmed_at             TIMESTAMPTZ,
    created_at               TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at               TIMESTAMPTZ   NOT NULL DEFAULT now(),
    version                  INTEGER       NOT NULL DEFAULT 0,
    CONSTRAINT uq_de_order_ref UNIQUE (order_ref),
    CONSTRAINT chk_de_dates CHECK (estimated_delivery_start <= estimated_delivery_end)
);
CREATE INDEX idx_de_order ON delivery_estimates (order_id);
CREATE INDEX idx_de_status_created ON delivery_estimates (status, created_at);

-- 6. The shipment keeps a link to the snapshot it was promised with (same database, so a real foreign key).
ALTER TABLE shipments ADD COLUMN delivery_estimate_id UUID REFERENCES delivery_estimates (id);
ALTER TABLE shipments ADD COLUMN estimated_delivery_start DATE;
CREATE INDEX idx_shipments_estimate ON shipments (delivery_estimate_id);

-- 7. Kafka consumer idempotency (OrderCreated / OrderCancelled).
CREATE TABLE processed_events (
    event_id     UUID         PRIMARY KEY,
    event_type   VARCHAR(60)  NOT NULL,
    processed_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------------------------------------------------------------------------------
-- Reference data
-- ---------------------------------------------------------------------------------------------------------------------------------------

-- Initial transit bands (from the business requirement). Change them through PUT /api/admin/shipping/delivery-rules, not here.
INSERT INTO delivery_estimation_rules (shipping_method, min_km, max_km, min_days, max_days) VALUES
    ('STANDARD',    0,   50, 1,  2),
    ('STANDARD',   50,  200, 2,  3),
    ('STANDARD',  200,  500, 3,  5),
    ('STANDARD',  500, 1000, 5,  7),
    ('STANDARD', 1000, NULL, 7, 10);

-- Fixed-date national holidays (gazetted; dates do not move). Festival holidays whose dates change every year are entered by an administrator.
INSERT INTO delivery_holiday_calendar (holiday_date, name) VALUES
    ('2026-12-25', 'Christmas Day'),
    ('2027-01-26', 'Republic Day'),
    ('2027-08-15', 'Independence Day'),
    ('2027-10-02', 'Gandhi Jayanti'),
    ('2027-12-25', 'Christmas Day');

-- Pincode centroids verified against OpenStreetMap Nominatim on 2026-12-17 (postalcode search, country IN). Any other pincode is
-- looked up on first use or imported from the India Post directory.
INSERT INTO pincode_directory (pincode, lookup_status, place_name, district, state, latitude, longitude, source, fetched_at) VALUES
    ('110001', 'FOUND', 'New Delhi',          'New Delhi',            'Delhi',       28.628982, 77.219272, 'OSM_NOMINATIM', '2026-12-17T00:00:00Z'),
    ('122001', 'FOUND', 'Sector 12A',         'Gurgaon',              'Haryana',     28.466899, 77.034761, 'OSM_NOMINATIM', '2026-12-17T00:00:00Z'),
    ('380001', 'FOUND', 'Ahmedabad',          'Ahmedabad',            'Gujarat',     23.022294, 72.591356, 'OSM_NOMINATIM', '2026-12-17T00:00:00Z'),
    ('400001', 'FOUND', 'F/S Ward',           'Mumbai City District', 'Maharashtra', 18.993810, 72.854669, 'OSM_NOMINATIM', '2026-12-17T00:00:00Z'),
    ('411001', 'FOUND', 'Pune',               'Pune',                 'Maharashtra', 18.532957, 73.879812, 'OSM_NOMINATIM', '2026-12-17T00:00:00Z'),
    ('500001', 'FOUND', 'Ward 78 Gunfoundry', 'Hyderabad',            'Telangana',   17.397273, 78.472720, 'OSM_NOMINATIM', '2026-12-17T00:00:00Z'),
    ('560001', 'FOUND', 'Sampangirama Nagar', 'Bengaluru Urban',      'Karnataka',   12.979704, 77.594695, 'OSM_NOMINATIM', '2026-12-17T00:00:00Z'),
    ('560102', 'FOUND', 'Agara',              'Bengaluru Urban',      'Karnataka',   12.915145, 77.650513, 'OSM_NOMINATIM', '2026-12-17T00:00:00Z'),
    ('600001', 'FOUND', 'Zone 5 Royapuram',   'Chennai District',     'Tamil Nadu',  13.083950, 80.271857, 'OSM_NOMINATIM', '2026-12-17T00:00:00Z'),
    ('700001', 'FOUND', 'Kolkata',            'Kolkata',              'West Bengal', 22.565876, 88.349586, 'OSM_NOMINATIM', '2026-12-17T00:00:00Z');

-- Initial delivery network: these metro sorting districts (STANDARD only; EXPRESS needs EXPRESS rules first). This is an operator decision, not geography: edit it with
-- PUT /api/admin/shipping/serviceability/{prefix}. Every other pincode is valid but not serviceable until added.
INSERT INTO pincode_serviceability (pincode_prefix, cod_available, express_available, notes) VALUES
    ('110', true, false, 'Initial network: Delhi'),
    ('122', true, false, 'Initial network: Gurugram'),
    ('380', true, false, 'Initial network: Ahmedabad'),
    ('400', true, false, 'Initial network: Mumbai'),
    ('411', true, false, 'Initial network: Pune'),
    ('500', true, false, 'Initial network: Hyderabad'),
    ('560', true, false, 'Initial network: Bengaluru'),
    ('600', true, false, 'Initial network: Chennai'),
    ('700', true, false, 'Initial network: Kolkata');
