-- support_db: customer/seller support tickets and the content the storefront shows (pages, banners, campaigns).
-- PDF sheet 2 names support_tickets, support_ticket_messages, support_ticket_assignments, campaigns, banners, content_pages, content_publication_history. Added (not approved).
-- user_id / assigned_to are LOGICAL references to identity_db.users.
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE ticket_categories (
    id     UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    code   VARCHAR(20) NOT NULL UNIQUE CONSTRAINT chk_tc_code CHECK (code ~ '^[A-Z][A-Z0-9_]{1,19}$'),
    name   VARCHAR(60) NOT NULL,
    audience VARCHAR(10) NOT NULL DEFAULT 'BOTH' CONSTRAINT chk_tc_aud CHECK (audience IN ('CUSTOMER','SELLER','BOTH')),
    active BOOLEAN     NOT NULL DEFAULT true
);

CREATE TABLE support_tickets (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    ticket_number VARCHAR(24)  NOT NULL UNIQUE,
    user_id       UUID         NOT NULL,
    user_type     VARCHAR(10)  NOT NULL CONSTRAINT chk_st_utype CHECK (user_type IN ('CUSTOMER','SELLER')),
    category_code VARCHAR(20)  NOT NULL REFERENCES ticket_categories (code),
    subject       VARCHAR(150) NOT NULL,
    status        VARCHAR(16)  NOT NULL DEFAULT 'OPEN' CONSTRAINT chk_st_status CHECK (status IN ('OPEN','IN_PROGRESS','WAITING_CUSTOMER','RESOLVED','CLOSED')),
    priority      VARCHAR(8)   NOT NULL DEFAULT 'NORMAL' CONSTRAINT chk_st_prio CHECK (priority IN ('LOW','NORMAL','HIGH','URGENT')),
    order_number  VARCHAR(30),
    assigned_to   UUID,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    resolved_at   TIMESTAMPTZ
);
CREATE INDEX idx_tickets_user ON support_tickets (user_id, created_at DESC);
CREATE INDEX idx_tickets_queue ON support_tickets (status, priority, created_at);
CREATE INDEX idx_tickets_assignee ON support_tickets (assigned_to, status);

CREATE TABLE support_ticket_messages (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    ticket_id   UUID         NOT NULL REFERENCES support_tickets (id),
    author_id   UUID,
    author_type VARCHAR(10)  NOT NULL CONSTRAINT chk_sm_atype CHECK (author_type IN ('CUSTOMER','SELLER','ADMIN','SYSTEM')),
    body        VARCHAR(4000) NOT NULL,
    internal    BOOLEAN      NOT NULL DEFAULT false,          -- staff-only note, never shown to the requester
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_messages_ticket ON support_ticket_messages (ticket_id, created_at);

CREATE TABLE support_ticket_assignments (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    ticket_id   UUID         NOT NULL REFERENCES support_tickets (id),
    assigned_to UUID,
    assigned_by UUID         NOT NULL,
    note        VARCHAR(200),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE support_ticket_history (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    ticket_id   UUID         NOT NULL REFERENCES support_tickets (id),
    field       VARCHAR(12)  NOT NULL CONSTRAINT chk_sh_field CHECK (field IN ('STATUS','PRIORITY','CREATED')),
    from_value  VARCHAR(20),
    to_value    VARCHAR(20)  NOT NULL,
    actor       VARCHAR(40)  NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_sth_ticket ON support_ticket_history (ticket_id, created_at);

CREATE TABLE content_pages (
    id           UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    slug         VARCHAR(60)   NOT NULL UNIQUE CONSTRAINT chk_cp_slug CHECK (slug ~ '^[a-z0-9][a-z0-9-]{1,59}$'),
    title        VARCHAR(120)  NOT NULL,
    body         VARCHAR(20000) NOT NULL,
    status       VARCHAR(10)   NOT NULL DEFAULT 'DRAFT' CONSTRAINT chk_cp_status CHECK (status IN ('DRAFT','PUBLISHED','ARCHIVED')),
    published_at TIMESTAMPTZ,
    created_by   VARCHAR(40)   NOT NULL,
    updated_by   VARCHAR(40)   NOT NULL,
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ   NOT NULL DEFAULT now()
);

CREATE TABLE banners (
    id         UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    title      VARCHAR(100) NOT NULL,
    subtitle   VARCHAR(200),
    image_url  VARCHAR(300),                                          -- same-site path or https URL only (checked in the service)
    link_url   VARCHAR(300),
    placement  VARCHAR(12)  NOT NULL CONSTRAINT chk_b_place CHECK (placement IN ('HOME_HERO','HOME_STRIP','SHOP_TOP')),
    status     VARCHAR(10)  NOT NULL DEFAULT 'DRAFT' CONSTRAINT chk_b_status CHECK (status IN ('DRAFT','PUBLISHED','ARCHIVED')),
    starts_at  TIMESTAMPTZ,
    ends_at    TIMESTAMPTZ,
    sort_order INTEGER      NOT NULL DEFAULT 0 CONSTRAINT chk_b_sort CHECK (sort_order BETWEEN 0 AND 1000),
    updated_by VARCHAR(40)  NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_b_window CHECK (ends_at IS NULL OR starts_at IS NULL OR ends_at > starts_at)
);
CREATE INDEX idx_banners_live ON banners (placement, status, sort_order);

CREATE TABLE campaigns (
    id          UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    name        VARCHAR(100)  NOT NULL,
    description VARCHAR(1000),
    status      VARCHAR(10)   NOT NULL DEFAULT 'DRAFT' CONSTRAINT chk_c_status CHECK (status IN ('DRAFT','PUBLISHED','ARCHIVED')),
    starts_at   TIMESTAMPTZ,
    ends_at     TIMESTAMPTZ,
    product_ids TEXT          NOT NULL DEFAULT '',                     -- comma separated catalogue product ids shown with the campaign (promotional content)
    updated_by  VARCHAR(40)   NOT NULL,
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT chk_c_window CHECK (ends_at IS NULL OR starts_at IS NULL OR ends_at > starts_at)
);

CREATE TABLE content_publication_history (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_type VARCHAR(10)  NOT NULL CONSTRAINT chk_cph_type CHECK (entity_type IN ('PAGE','BANNER','CAMPAIGN')),
    entity_id   UUID         NOT NULL,
    action      VARCHAR(12)  NOT NULL CONSTRAINT chk_cph_action CHECK (action IN ('CREATED','UPDATED','PUBLISHED','UNPUBLISHED','ARCHIVED')),
    actor       VARCHAR(40)  NOT NULL,
    note        VARCHAR(200),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_cph_entity ON content_publication_history (entity_type, entity_id, created_at);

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

INSERT INTO ticket_categories (code, name, audience) VALUES
 ('ORDER',    'Order or delivery problem', 'CUSTOMER'),
 ('PAYMENT',  'Payment or refund',         'BOTH'),
 ('RETURN',   'Return or exchange',        'CUSTOMER'),
 ('ACCOUNT',  'My account',                'BOTH'),
 ('PRODUCT',  'Product listing',           'SELLER'),
 ('SETTLE',   'Settlement or payout',      'SELLER'),
 ('OTHER',    'Something else',            'BOTH');

INSERT INTO content_pages (slug, title, body, status, published_at, created_by, updated_by) VALUES
 ('about',   'About us',   'MarketHub is a multi-vendor marketplace where independent sellers list products and we handle checkout, payment, delivery tracking, returns and refunds.', 'PUBLISHED', now(), 'seed', 'seed'),
 ('shipping-and-returns', 'Shipping and returns', 'Orders ship from the seller. You can request a return within the return window shown on your order once an item has been delivered. Refunds go back to the original payment method.', 'PUBLISHED', now(), 'seed', 'seed'),
 ('help',    'Help centre', 'Find answers about orders, payments, returns and your account. If you cannot find what you need, raise a support ticket from your account.', 'PUBLISHED', now(), 'seed', 'seed');
