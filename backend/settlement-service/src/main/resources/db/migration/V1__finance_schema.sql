-- finance_settlement_db. Approved: commission_rules 5, seller_commissions 9, seller_settlements 9, seller_payouts 7 (names inferred from counts).
-- Added (not approved): columns marked "added", settlement_runs (idempotent run log), outbox_events. All money is NUMERIC(12,2); rates NUMERIC(5,2).
-- seller_id / order_id / order_item_id are LOGICAL references to other services.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE commission_rules (
    id           UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    scope_type   VARCHAR(10)   NOT NULL CONSTRAINT chk_rule_scope CHECK (scope_type IN ('GLOBAL','SELLER')),
    scope_value  VARCHAR(40),
    rate_percent NUMERIC(5,2)  NOT NULL CONSTRAINT chk_rate CHECK (rate_percent >= 0 AND rate_percent <= 50),
    status       VARCHAR(10)   NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_rule_status CHECK (status IN ('ACTIVE','INACTIVE')),
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),   -- added
    created_by   UUID,                                    -- added
    CONSTRAINT chk_scope_value CHECK ((scope_type = 'GLOBAL' AND scope_value IS NULL) OR (scope_type = 'SELLER' AND scope_value IS NOT NULL))
);
CREATE UNIQUE INDEX uq_one_active_global ON commission_rules (scope_type) WHERE scope_type = 'GLOBAL' AND status = 'ACTIVE';
CREATE UNIQUE INDEX uq_one_active_seller_rule ON commission_rules (scope_value) WHERE scope_type = 'SELLER' AND status = 'ACTIVE';

CREATE TABLE seller_settlements (
    id               UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    seller_id        VARCHAR(40)   NOT NULL,
    period_start     TIMESTAMPTZ   NOT NULL,
    period_end       TIMESTAMPTZ   NOT NULL,
    gross_total      NUMERIC(12,2) NOT NULL DEFAULT 0,
    commission_total NUMERIC(12,2) NOT NULL DEFAULT 0,
    refund_total     NUMERIC(12,2) NOT NULL DEFAULT 0,
    net_payable      NUMERIC(12,2) NOT NULL DEFAULT 0,
    status           VARCHAR(10)   NOT NULL DEFAULT 'DRAFT' CONSTRAINT chk_settlement_status CHECK (status IN ('DRAFT','APPROVED','PAID','VOID')),
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),   -- added
    approved_by      UUID,                                    -- added
    approved_at      TIMESTAMPTZ,                             -- added
    CONSTRAINT chk_period CHECK (period_end > period_start)
);
CREATE INDEX idx_settlement_seller ON seller_settlements (seller_id, period_end DESC);
CREATE INDEX idx_settlement_status ON seller_settlements (status, created_at DESC);

CREATE TABLE seller_commissions (
    id                UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    seller_id         VARCHAR(40)   NOT NULL,
    order_id          UUID          NOT NULL,
    order_item_id     UUID          NOT NULL UNIQUE,             -- one commission per delivered item: reruns can never double count
    gross_amount      NUMERIC(12,2) NOT NULL CONSTRAINT chk_gross CHECK (gross_amount > 0),
    commission_rate   NUMERIC(5,2)  NOT NULL,
    commission_amount NUMERIC(12,2) NOT NULL CONSTRAINT chk_comm CHECK (commission_amount >= 0),
    net_amount        NUMERIC(12,2) NOT NULL,
    status            VARCHAR(10)   NOT NULL DEFAULT 'EARNED' CONSTRAINT chk_comm_status CHECK (status IN ('EARNED','SETTLED')),
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),      -- added
    settlement_id     UUID REFERENCES seller_settlements (id),   -- added
    order_number      VARCHAR(30)   NOT NULL,                    -- added
    sku               VARCHAR(40)   NOT NULL,                    -- added
    refunded_amount   NUMERIC(12,2) NOT NULL DEFAULT 0,          -- added: gross refunded so far for this item
    commission_reversed NUMERIC(12,2) NOT NULL DEFAULT 0         -- added: commission given back on that refund
);
CREATE INDEX idx_comm_seller ON seller_commissions (seller_id, status);
CREATE INDEX idx_comm_settlement ON seller_commissions (settlement_id);

CREATE TABLE seller_payouts (
    id            UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    settlement_id UUID          NOT NULL UNIQUE REFERENCES seller_settlements (id),
    seller_id     VARCHAR(40)   NOT NULL,
    amount        NUMERIC(12,2) NOT NULL CONSTRAINT chk_payout_amount CHECK (amount > 0),
    bank_ref      VARCHAR(60),
    status        VARCHAR(10)   NOT NULL DEFAULT 'PENDING' CONSTRAINT chk_payout_status CHECK (status IN ('PENDING','PAID','FAILED')),
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    paid_at       TIMESTAMPTZ                                     -- added
);
CREATE INDEX idx_payout_seller ON seller_payouts (seller_id, created_at DESC);

-- added: one row per refund already netted against a seller (idempotent refund accounting)
CREATE TABLE settlement_refund_applied (
    refund_id     UUID          NOT NULL,
    order_item_id UUID          NOT NULL,
    amount        NUMERIC(12,2) NOT NULL,
    settlement_id UUID          REFERENCES seller_settlements (id),
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    PRIMARY KEY (refund_id, order_item_id)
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