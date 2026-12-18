-- PDF steps 24-25: reverse pickup of returned goods. Added (not in the approved column counts).
CREATE TABLE return_pickups (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    return_id    UUID         NOT NULL REFERENCES returns (id),
    pickup_ref   VARCHAR(30)  NOT NULL UNIQUE,
    status       VARCHAR(10)  NOT NULL DEFAULT 'SCHEDULED' CONSTRAINT chk_pickup_status CHECK (status IN ('SCHEDULED','PICKED_UP','RECEIVED','FAILED','CANCELLED')),
    pickup_date  DATE         NOT NULL,
    time_slot    VARCHAR(11)  NOT NULL CONSTRAINT chk_pickup_slot CHECK (time_slot IN ('09:00-12:00','12:00-15:00','15:00-18:00')),
    recipient_name VARCHAR(120) NOT NULL,
    phone        VARCHAR(16)  NOT NULL,
    address_text VARCHAR(400) NOT NULL,
    postal_code  VARCHAR(6)   NOT NULL,
    note         VARCHAR(200),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_one_open_pickup_per_return ON return_pickups (return_id) WHERE status IN ('SCHEDULED','PICKED_UP');
CREATE INDEX idx_pickups_return ON return_pickups (return_id, created_at);

CREATE TABLE return_pickup_events (
    id         UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    pickup_id  UUID        NOT NULL REFERENCES return_pickups (id),
    status     VARCHAR(10) NOT NULL,
    note       VARCHAR(200) NOT NULL,
    actor      VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_pickup_events ON return_pickup_events (pickup_id, created_at);
