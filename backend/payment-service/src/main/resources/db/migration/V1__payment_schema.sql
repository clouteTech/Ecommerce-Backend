-- payment_db. Approved: payments 9, payment_transactions 7, payment_refunds 6 (names inferred from counts). Added columns are marked; outbox_events is standard.
-- order_id / user_id / return_id are LOGICAL references to other services.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE payments (
    id         UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id   UUID          NOT NULL,
    user_id    UUID          NOT NULL,
    amount     NUMERIC(12,2) NOT NULL CONSTRAINT chk_pay_amount CHECK (amount > 0),
    currency   VARCHAR(3)    NOT NULL DEFAULT 'INR',
    method     VARCHAR(10)   NOT NULL DEFAULT 'ONLINE',
    status     VARCHAR(12)   NOT NULL DEFAULT 'INITIATED' CONSTRAINT chk_pay_status CHECK (status IN ('INITIATED','SUCCESS','FAILED','REFUNDED','PARTIALLY_REFUNDED')),
    provider   VARCHAR(20)   NOT NULL,
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ   NOT NULL DEFAULT now(),   -- added
    attempt_no INTEGER       NOT NULL DEFAULT 1,       -- added
    failure_reason VARCHAR(200),                       -- added
    version    INTEGER       NOT NULL DEFAULT 0        -- added
);
CREATE INDEX idx_payments_order ON payments (order_id, attempt_no);
CREATE UNIQUE INDEX uq_one_successful_payment ON payments (order_id) WHERE status IN ('SUCCESS','REFUNDED','PARTIALLY_REFUNDED');

CREATE TABLE payment_transactions (
    id              UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    payment_id      UUID          NOT NULL REFERENCES payments (id),
    type            VARCHAR(10)   NOT NULL CONSTRAINT chk_txn_type CHECK (type IN ('CHARGE','REFUND')),
    status          VARCHAR(10)   NOT NULL CONSTRAINT chk_txn_status CHECK (status IN ('SUCCESS','FAILED')),
    provider_txn_id VARCHAR(80)   NOT NULL UNIQUE,     -- the provider's event/transaction id: replays of the same webhook are recognised by this
    amount          NUMERIC(12,2) NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    note            VARCHAR(200)                       -- added
);
CREATE INDEX idx_txn_payment ON payment_transactions (payment_id, created_at);

CREATE TABLE payment_refunds (
    id         UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    payment_id UUID          NOT NULL REFERENCES payments (id),
    amount     NUMERIC(12,2) NOT NULL CONSTRAINT chk_refund_amount CHECK (amount > 0),
    status     VARCHAR(12)   NOT NULL DEFAULT 'PROCESSING' CONSTRAINT chk_refund_status CHECK (status IN ('PROCESSING','COMPLETED','FAILED')),
    reason     VARCHAR(300)  NOT NULL,
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now(),
    refund_ref   VARCHAR(60) NOT NULL UNIQUE,          -- added: idempotency reference (order/return based)
    return_id    UUID,                                  -- added
    processed_at TIMESTAMPTZ                            -- added
);
CREATE INDEX idx_refunds_payment ON payment_refunds (payment_id);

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
