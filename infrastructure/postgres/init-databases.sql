-- Run once as a PostgreSQL superuser (start-project.ps1 does this via psql).
-- Creates one database per service. Idempotent via \gexec.
SELECT format('CREATE DATABASE %I', d)
FROM unnest(ARRAY[
  'identity_db','authorization_db','admin_management_db','seller_management_db',
  'inventory_db','guest_db','customer_db','cart_db','order_db','payment_db',
  'shipping_db','returns_refunds_db','finance_settlement_db','notification_db',
  'audit_db','platform_config_db'
]) AS d
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = d)
\gexec

-- added for the Pricing/Offers/Coupons module (not in the approved inventory)
SELECT 'CREATE DATABASE pricing_db' WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'pricing_db')\gexec

-- added for the PDF gap modules (loyalty, support and content, analytics); not in the approved inventory
SELECT 'CREATE DATABASE loyalty_db' WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'loyalty_db')\gexec
SELECT 'CREATE DATABASE support_db' WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'support_db')\gexec
SELECT 'CREATE DATABASE analytics_db' WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'analytics_db')\gexec
