-- PDF step 16: customer consents. Versioned legal/marketing documents, the customer's current choice, and an append-only history. Added (not approved).
CREATE TABLE consent_documents (
    id           UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    consent_type VARCHAR(12)   NOT NULL CONSTRAINT chk_cd_type CHECK (consent_type IN ('PRIVACY','TERMS','MARKETING')),
    version      VARCHAR(20)   NOT NULL,
    title        VARCHAR(120)  NOT NULL,
    content      VARCHAR(4000) NOT NULL,
    mandatory    BOOLEAN       NOT NULL,
    status       VARCHAR(10)   NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_cd_status CHECK (status IN ('ACTIVE','RETIRED')),
    published_by VARCHAR(40)   NOT NULL,
    published_at TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_consent_doc_version UNIQUE (consent_type, version)
);
CREATE UNIQUE INDEX uq_one_active_doc_per_type ON consent_documents (consent_type) WHERE status = 'ACTIVE';

CREATE TABLE customer_consents (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    customer_id  UUID         NOT NULL REFERENCES customer_profiles (id),
    consent_type VARCHAR(12)  NOT NULL CONSTRAINT chk_cc_type CHECK (consent_type IN ('PRIVACY','TERMS','MARKETING')),
    version      VARCHAR(20)  NOT NULL,
    status       VARCHAR(10)  NOT NULL CONSTRAINT chk_cc_status CHECK (status IN ('GRANTED','WITHDRAWN')),
    granted_at   TIMESTAMPTZ,
    withdrawn_at TIMESTAMPTZ,
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_customer_consent UNIQUE (customer_id, consent_type)
);

CREATE TABLE consent_history (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    customer_id  UUID         NOT NULL REFERENCES customer_profiles (id),
    consent_type VARCHAR(12)  NOT NULL,
    version      VARCHAR(20)  NOT NULL,
    action       VARCHAR(10)  NOT NULL CONSTRAINT chk_ch_action CHECK (action IN ('GRANTED','WITHDRAWN')),
    source       VARCHAR(12)  NOT NULL CONSTRAINT chk_ch_source CHECK (source IN ('REGISTRATION','PROFILE','CHECKOUT','ADMIN')),
    ip_hash      VARCHAR(64),                                   -- SHA-256 of the address, never the address itself
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_consent_history ON consent_history (customer_id, created_at DESC);

INSERT INTO consent_documents (consent_type, version, title, content, mandatory, published_by) VALUES
 ('TERMS',     '1.0', 'Terms and conditions', 'By placing orders you agree to the marketplace terms: orders are fulfilled by independent sellers, returns follow the return window shown on each order, and prices include tax.', true,  'seed'),
 ('PRIVACY',   '1.0', 'Privacy policy',        'We use your name, contact details, addresses and order history to run your account and deliver your orders. We do not sell your data. You can ask for your data to be corrected or your account closed.', true,  'seed'),
 ('MARKETING', '1.0', 'Offers and updates',    'Send me offers, new arrivals and promotions by email. You can change this at any time.', false, 'seed');
