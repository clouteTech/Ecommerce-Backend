-- platform_config_db. Approved: platform_settings 7, system_configurations 8, security_configurations 9, feature_flags 8, config_change_requests 10 (names inferred from counts).
-- Added (not approved): config_change_requests.reason, outbox_events. Never store secrets here: values are visible to administrators and settings/flags are served publicly.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE platform_settings (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    setting_key   VARCHAR(80)  NOT NULL UNIQUE,
    setting_value VARCHAR(500) NOT NULL,
    value_type    VARCHAR(10)  NOT NULL CONSTRAINT chk_ps_type CHECK (value_type IN ('STRING','NUMBER','BOOLEAN')),
    description   VARCHAR(200) NOT NULL,
    updated_by    VARCHAR(60)  NOT NULL DEFAULT 'system',
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE system_configurations (
    id                UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    config_key        VARCHAR(80)  NOT NULL UNIQUE,
    config_value      VARCHAR(500) NOT NULL,
    category          VARCHAR(20)  NOT NULL CONSTRAINT chk_sc_cat CHECK (category IN ('CART','SHIPPING','TAX','RETURNS','PAYMENT','CATALOG','OTHER')),
    value_type        VARCHAR(10)  NOT NULL CONSTRAINT chk_sc_type CHECK (value_type IN ('STRING','NUMBER','BOOLEAN')),
    requires_approval BOOLEAN      NOT NULL DEFAULT false,
    updated_by        VARCHAR(60)  NOT NULL DEFAULT 'system',
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE security_configurations (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    config_key   VARCHAR(80)  NOT NULL UNIQUE,
    config_value VARCHAR(200) NOT NULL,
    value_type   VARCHAR(10)  NOT NULL CONSTRAINT chk_sec_type CHECK (value_type IN ('NUMBER','BOOLEAN')),
    min_value    NUMERIC(12,2),
    max_value    NUMERIC(12,2),
    description  VARCHAR(200) NOT NULL,
    updated_by   VARCHAR(60)  NOT NULL DEFAULT 'system',
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE feature_flags (
    id              UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    flag_key        VARCHAR(60)  NOT NULL UNIQUE,
    description     VARCHAR(200) NOT NULL,
    enabled         BOOLEAN      NOT NULL DEFAULT false,
    rollout_percent INTEGER      NOT NULL DEFAULT 100 CONSTRAINT chk_rollout CHECK (rollout_percent BETWEEN 0 AND 100),
    updated_by      VARCHAR(60)  NOT NULL DEFAULT 'system',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE config_change_requests (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    target_type  VARCHAR(10)  NOT NULL CONSTRAINT chk_ccr_target CHECK (target_type IN ('SYSTEM','SECURITY')),
    target_key   VARCHAR(80)  NOT NULL,
    old_value    VARCHAR(500),
    new_value    VARCHAR(500) NOT NULL,
    status       VARCHAR(10)  NOT NULL DEFAULT 'PENDING' CONSTRAINT chk_ccr_status CHECK (status IN ('PENDING','APPROVED','REJECTED')),
    requested_by VARCHAR(60)  NOT NULL,
    requested_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    decided_by   VARCHAR(60),
    decided_at   TIMESTAMPTZ,
    reason       VARCHAR(300),                                       -- added
    CONSTRAINT chk_four_eyes CHECK (decided_by IS NULL OR decided_by <> requested_by)  -- the requester can never approve their own change
);
CREATE INDEX idx_ccr_status ON config_change_requests (status, requested_at DESC);
CREATE UNIQUE INDEX uq_one_pending_per_key ON config_change_requests (target_type, target_key) WHERE status = 'PENDING';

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

-- sample configuration
INSERT INTO platform_settings (setting_key, setting_value, value_type, description) VALUES
 ('site.name','MarketHub','STRING','Marketplace name shown in the storefront'),
 ('site.support_email','support@markethub.example','STRING','Support contact shown to customers'),
 ('site.currency','INR','STRING','Currency code for all prices'),
 ('site.announcement','','STRING','Optional banner text shown on the storefront (empty = hidden)');
INSERT INTO system_configurations (config_key, config_value, category, value_type, requires_approval) VALUES
 ('shipping.fee_per_seller','49.00','SHIPPING','NUMBER',false),
 ('shipping.free_threshold','999.00','SHIPPING','NUMBER',false),
 ('tax.gst_percent','18','TAX','NUMBER',true),
 ('returns.window_days','7','RETURNS','NUMBER',false),
 ('cart.max_qty_per_sku','10','CART','NUMBER',false),
 ('payment.max_attempts','5','PAYMENT','NUMBER',true);
INSERT INTO security_configurations (config_key, config_value, value_type, min_value, max_value, description) VALUES
 ('security.login_max_attempts','5','NUMBER',3,10,'Failed sign-ins before an account is locked (recorded policy; Identity applies its own startup value until it is wired to read this)'),
 ('security.lockout_minutes','15','NUMBER',5,240,'How long a locked account stays locked (recorded policy; see above)'),
 ('security.require_admin_mfa','true','BOOLEAN',NULL,NULL,'Administrators must use an authenticator app (enforced by design, shown for transparency)');
INSERT INTO feature_flags (flag_key, description, enabled, rollout_percent) VALUES
 ('reviews_enabled','Customers can write product reviews',true,100),
 ('wishlist_enabled','Customers can save products to a wishlist',true,100),
 ('cod_enabled','Cash on delivery at checkout',true,100),
 ('maintenance_banner','Show a maintenance notice on the storefront',false,100);