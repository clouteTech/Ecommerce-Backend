-- pricing_db: NOT part of the approved inventory (which has no pricing service). Added for the Pricing / Offers / Coupons module; see docs/db/pricing_db.md.
-- All money is NUMERIC(12,2). user_id / seller_id / sku / category ids are logical references to other services.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE price_history (
    id         UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    sku        VARCHAR(40)   NOT NULL,
    seller_id  UUID          NOT NULL,
    old_price  NUMERIC(12,2) CONSTRAINT chk_old_price CHECK (old_price IS NULL OR old_price > 0),
    new_price  NUMERIC(12,2) NOT NULL CONSTRAINT chk_new_price CHECK (new_price > 0),
    changed_by UUID          NOT NULL,
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX idx_price_history_sku ON price_history (sku, created_at DESC);
CREATE INDEX idx_price_history_seller ON price_history (seller_id, created_at DESC);

CREATE TABLE promotions (
    id          UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    name        VARCHAR(100)  NOT NULL,
    kind        VARCHAR(10)   NOT NULL CONSTRAINT chk_promo_kind CHECK (kind IN ('DISCOUNT','OFFER','CAMPAIGN')),
    discount_type VARCHAR(10) NOT NULL CONSTRAINT chk_promo_dtype CHECK (discount_type IN ('PERCENT','FIXED')),
    discount_value NUMERIC(12,2) NOT NULL CONSTRAINT chk_promo_value CHECK (discount_value > 0),
    scope_type  VARCHAR(10)   NOT NULL DEFAULT 'ALL' CONSTRAINT chk_promo_scope CHECK (scope_type IN ('ALL','CATEGORY','SELLER','PRODUCT')),
    scope_value VARCHAR(60),
    starts_at   TIMESTAMPTZ   NOT NULL,
    ends_at     TIMESTAMPTZ   NOT NULL,
    status      VARCHAR(10)   NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_promo_status CHECK (status IN ('ACTIVE','INACTIVE')),
    created_by  UUID          NOT NULL,
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT chk_promo_dates CHECK (ends_at > starts_at),
    CONSTRAINT chk_promo_pct CHECK (discount_type <> 'PERCENT' OR discount_value <= 90),
    CONSTRAINT chk_promo_scope_value CHECK (scope_type = 'ALL' OR scope_value IS NOT NULL)
);
CREATE INDEX idx_promotions_active ON promotions (status, starts_at, ends_at);

CREATE TABLE coupons (
    id               UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    code             VARCHAR(30)   NOT NULL UNIQUE,
    description      VARCHAR(200)  NOT NULL,
    discount_type    VARCHAR(10)   NOT NULL CONSTRAINT chk_coupon_dtype CHECK (discount_type IN ('PERCENT','FIXED')),
    discount_value   NUMERIC(12,2) NOT NULL CONSTRAINT chk_coupon_value CHECK (discount_value > 0),
    min_order_amount NUMERIC(12,2) NOT NULL DEFAULT 0 CONSTRAINT chk_coupon_min CHECK (min_order_amount >= 0),
    max_discount     NUMERIC(12,2) CONSTRAINT chk_coupon_max CHECK (max_discount IS NULL OR max_discount > 0),
    usage_limit      INTEGER CONSTRAINT chk_usage_limit CHECK (usage_limit IS NULL OR usage_limit > 0),
    used_count       INTEGER       NOT NULL DEFAULT 0 CONSTRAINT chk_used_count CHECK (used_count >= 0),
    per_user_limit   INTEGER       NOT NULL DEFAULT 1 CONSTRAINT chk_per_user CHECK (per_user_limit > 0),
    valid_from       TIMESTAMPTZ   NOT NULL,
    valid_to         TIMESTAMPTZ   NOT NULL,
    category_id      VARCHAR(60),
    seller_id        UUID,
    restricted_user_id UUID,
    status           VARCHAR(10)   NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_coupon_status CHECK (status IN ('ACTIVE','INACTIVE')),
    created_by       UUID          NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT chk_coupon_dates CHECK (valid_to > valid_from),
    CONSTRAINT chk_coupon_pct CHECK (discount_type <> 'PERCENT' OR discount_value <= 90),
    CONSTRAINT chk_used_le_limit CHECK (usage_limit IS NULL OR used_count <= usage_limit)
);

CREATE TABLE coupon_redemptions (
    id              UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    coupon_id       UUID          NOT NULL REFERENCES coupons (id),
    user_id         UUID          NOT NULL,
    order_ref       VARCHAR(60)   NOT NULL,
    discount_amount NUMERIC(12,2) NOT NULL CONSTRAINT chk_redeem_amount CHECK (discount_amount > 0),
    status          VARCHAR(10)   NOT NULL DEFAULT 'APPLIED' CONSTRAINT chk_redeem_status CHECK (status IN ('APPLIED','REVERSED')),
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_redemption_order UNIQUE (coupon_id, order_ref)
);
CREATE INDEX idx_redemptions_user ON coupon_redemptions (coupon_id, user_id);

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
