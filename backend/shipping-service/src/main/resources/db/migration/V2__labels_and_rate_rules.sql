-- PDF step 20: shipping label per shipment, and the carrier rate rules. Both are added (not in the approved column counts).
CREATE TABLE shipping_labels (
    id                 UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    shipment_id        UUID          NOT NULL REFERENCES shipments (id),
    label_number       VARCHAR(40)   NOT NULL UNIQUE,
    carrier            VARCHAR(20)   NOT NULL,
    status             VARCHAR(10)   NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_label_status CHECK (status IN ('ACTIVE','CANCELLED')),
    weight_grams       INTEGER       NOT NULL CONSTRAINT chk_label_weight CHECK (weight_grams BETWEEN 1 AND 50000),
    recipient_name     VARCHAR(120)  NOT NULL,
    phone              VARCHAR(16)   NOT NULL,
    address_text       VARCHAR(400)  NOT NULL,
    postal_code        VARCHAR(6)    NOT NULL,
    cod_amount         NUMERIC(12,2) NOT NULL DEFAULT 0 CONSTRAINT chk_label_cod CHECK (cod_amount >= 0),
    generated_by       VARCHAR(40)   NOT NULL,
    generated_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    cancelled_at       TIMESTAMPTZ,
    cancel_reason      VARCHAR(200),
    download_count     INTEGER       NOT NULL DEFAULT 0,
    last_downloaded_at TIMESTAMPTZ
);
CREATE UNIQUE INDEX uq_one_active_label_per_shipment ON shipping_labels (shipment_id) WHERE status = 'ACTIVE';
CREATE INDEX idx_labels_shipment ON shipping_labels (shipment_id, generated_at);

CREATE TABLE shipping_rate_rules (
    id                UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    carrier           VARCHAR(20)   NOT NULL REFERENCES carriers (code),
    destination_state VARCHAR(60),                                   -- NULL = any state
    weight_min_grams  INTEGER       NOT NULL CONSTRAINT chk_rr_min CHECK (weight_min_grams >= 0),
    weight_max_grams  INTEGER       NOT NULL,
    base_rate         NUMERIC(12,2) NOT NULL CONSTRAINT chk_rr_rate CHECK (base_rate >= 0),
    status            VARCHAR(10)   NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_rr_status CHECK (status IN ('ACTIVE','INACTIVE')),
    created_by        VARCHAR(40)   NOT NULL,
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT chk_rr_range CHECK (weight_max_grams > weight_min_grams)
);
CREATE INDEX idx_rate_rules_lookup ON shipping_rate_rules (carrier, status, weight_min_grams);
