-- seller_management_db: seller_profiles 8, seller_kyc_documents 7, seller_bank_accounts 9, seller_status_history 7 + standard outbox_events.
-- user_id and changed_by are LOGICAL references to identity_db.users. KYC files live in MinIO; only the object key is stored here.
CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE SEQUENCE seller_code_seq START WITH 3 INCREMENT BY 1;

CREATE TABLE seller_profiles (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    seller_code   VARCHAR(20)  NOT NULL UNIQUE,
    user_id       UUID         NOT NULL UNIQUE,
    business_name VARCHAR(150) NOT NULL,
    status        VARCHAR(20)  NOT NULL DEFAULT 'DRAFT' CONSTRAINT chk_seller_status CHECK (status IN ('DRAFT','UNDER_REVIEW','APPROVED','REJECTED','RESUBMIT_REQUIRED','SUSPENDED')),
    version       INTEGER      NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_seller_profiles_status ON seller_profiles (status);

CREATE TABLE seller_kyc_documents (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    seller_id     UUID         NOT NULL REFERENCES seller_profiles (id),
    document_type VARCHAR(20)  NOT NULL CONSTRAINT chk_doc_type CHECK (document_type IN ('PAN','GST','ADDRESS_PROOF')),
    object_key    VARCHAR(200) NOT NULL UNIQUE,
    original_name VARCHAR(200) NOT NULL,
    status        VARCHAR(10)  NOT NULL DEFAULT 'PENDING' CONSTRAINT chk_doc_status CHECK (status IN ('PENDING','VERIFIED','REJECTED')),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);
-- one current document per type (a replacement deletes the previous row)
CREATE UNIQUE INDEX uq_kyc_seller_type ON seller_kyc_documents (seller_id, document_type);

CREATE TABLE seller_bank_accounts (
    id                        UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    seller_id                 UUID         NOT NULL REFERENCES seller_profiles (id),
    account_holder            VARCHAR(120) NOT NULL,
    bank_name                 VARCHAR(100) NOT NULL,
    ifsc                      VARCHAR(11)  NOT NULL,
    account_number_ciphertext VARCHAR(300) NOT NULL,
    account_last4             VARCHAR(4)   NOT NULL,
    status                    VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_bank_status CHECK (status IN ('ACTIVE','INACTIVE')),
    created_at                TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_bank_one_active ON seller_bank_accounts (seller_id) WHERE status = 'ACTIVE';

CREATE TABLE seller_status_history (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    seller_id   UUID         NOT NULL REFERENCES seller_profiles (id),
    from_status VARCHAR(20),
    to_status   VARCHAR(20)  NOT NULL,
    reason      VARCHAR(300) NOT NULL,
    changed_by  UUID         NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_seller_history ON seller_status_history (seller_id, created_at DESC);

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