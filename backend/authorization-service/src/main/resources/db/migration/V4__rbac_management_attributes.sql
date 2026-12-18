-- Additive only: new columns, new permissions and grants. No table, column or row is dropped.
ALTER TABLE roles ADD COLUMN description VARCHAR(200);
ALTER TABLE roles ADD COLUMN version INTEGER NOT NULL DEFAULT 0;

ALTER TABLE permissions ADD COLUMN name      VARCHAR(80);
ALTER TABLE permissions ADD COLUMN resource  VARCHAR(40);
ALTER TABLE permissions ADD COLUMN action    VARCHAR(20);
ALTER TABLE permissions ADD COLUMN status    VARCHAR(10) NOT NULL DEFAULT 'ACTIVE' CONSTRAINT chk_permissions_status CHECK (status IN ('ACTIVE','INACTIVE'));
ALTER TABLE permissions ADD COLUMN is_system BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE permissions ADD COLUMN version   INTEGER NOT NULL DEFAULT 0;

-- Existing codes are VERB_RESOURCE (MANAGE_USERS -> action MANAGE, resource USERS). Only the codes seeded by V2 are
-- marked built-in (protected from deactivation), because services check them.
UPDATE permissions SET
    name      = left(initcap(replace(code, '_', ' ')), 80),
    action    = left(split_part(code, '_', 1), 20),
    resource  = left(COALESCE(NULLIF(substr(code, length(split_part(code, '_', 1)) + 2), ''), code), 40),
    is_system = id::text LIKE '00000000-0000-0000-0002-%';

ALTER TABLE permissions ALTER COLUMN name SET NOT NULL;
ALTER TABLE permissions ALTER COLUMN resource SET NOT NULL;
ALTER TABLE permissions ALTER COLUMN action SET NOT NULL;
CREATE INDEX idx_permissions_resource ON permissions (resource, action);

-- Product management permissions (PRODUCT_EXPORT is intentionally left to be created through the API).
INSERT INTO permissions (code, name, resource, action, description, super_admin_only, is_system) VALUES
 ('PRODUCT_VIEW',   'View Products',   'PRODUCT', 'VIEW',   'Staff: list and view products',        FALSE, TRUE),
 ('PRODUCT_CREATE', 'Create Products', 'PRODUCT', 'CREATE', 'Staff: create a product for a seller', FALSE, TRUE),
 ('PRODUCT_UPDATE', 'Update Products', 'PRODUCT', 'UPDATE', 'Staff: edit a draft product',          FALSE, TRUE),
 ('PRODUCT_DELETE', 'Delete Products', 'PRODUCT', 'DELETE', 'Staff: archive a product',             FALSE, TRUE)
ON CONFLICT (code) DO NOTHING;

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r CROSS JOIN permissions p
WHERE p.code IN ('PRODUCT_VIEW','PRODUCT_CREATE','PRODUCT_UPDATE','PRODUCT_DELETE')
  AND (r.code = 'SUPER_ADMIN' OR (r.code = 'ADMIN' AND p.code = 'PRODUCT_VIEW'))
ON CONFLICT DO NOTHING;
