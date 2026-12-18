-- PDF step 16: tax rates by country / state / product tax class with a validity window and history. Added (not approved).
-- The class names (STANDARD, REDUCED, ZERO) are examples seeded for India GST; admins can add classes and states.
CREATE TABLE tax_rates (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    country      VARCHAR(2)   NOT NULL DEFAULT 'IN',
    state        VARCHAR(60),                                   -- NULL = the whole country
    tax_class    VARCHAR(30)  NOT NULL CONSTRAINT chk_tax_class CHECK (tax_class ~ '^[A-Z][A-Z0-9_]{1,29}$'),
    rate_percent NUMERIC(5,2) NOT NULL CONSTRAINT chk_tax_rate CHECK (rate_percent >= 0 AND rate_percent <= 100),
    valid_from   DATE         NOT NULL,
    valid_to     DATE,
    status       VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_tax_status CHECK (status IN ('ACTIVE','INACTIVE')),
    created_by   VARCHAR(40)  NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_tax_window CHECK (valid_to IS NULL OR valid_to >= valid_from)
);
CREATE INDEX idx_tax_lookup ON tax_rates (country, tax_class, status, valid_from);

CREATE TABLE tax_rate_history (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tax_rate_id UUID         NOT NULL REFERENCES tax_rates (id),
    action      VARCHAR(12)  NOT NULL CONSTRAINT chk_taxh_action CHECK (action IN ('CREATED','UPDATED','DEACTIVATED','ACTIVATED')),
    old_rate    NUMERIC(5,2),
    new_rate    NUMERIC(5,2),
    reason      VARCHAR(200),
    changed_by  VARCHAR(40)  NOT NULL,
    changed_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_taxh_rate ON tax_rate_history (tax_rate_id, changed_at);

INSERT INTO tax_rates (id, country, state, tax_class, rate_percent, valid_from, created_by) VALUES
 (gen_random_uuid(), 'IN', NULL, 'STANDARD', 18.00, DATE '2024-01-01', 'seed'),
 (gen_random_uuid(), 'IN', NULL, 'REDUCED',   5.00, DATE '2024-01-01', 'seed'),
 (gen_random_uuid(), 'IN', NULL, 'ZERO',      0.00, DATE '2024-01-01', 'seed');
INSERT INTO tax_rate_history (tax_rate_id, action, new_rate, reason, changed_by) SELECT id, 'CREATED', rate_percent, 'Seeded default', 'seed' FROM tax_rates;
