-- Migration 003 for auth_db: add product.manage and customer.manage permissions for OWNER and MANAGER.
-- Run manually against an initialized auth_db (after 002_seed_auth_catalog):
--   psql -U postgres -d auth_db -v ON_ERROR_STOP=1 -f /db/migrations/auth_db/003_more_permissions.sql

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_auth_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '003_more_permissions'
) AS apply_migration \gset

\if :apply_migration
INSERT INTO permissions (permission_code, service_name, description) VALUES
    ('product.manage', 'product', 'Quản lý danh mục và sản phẩm của hộ kinh doanh'),
    ('customer.manage', 'customer', 'Quản lý thông tin khách hàng của hộ kinh doanh')
ON CONFLICT (permission_code) DO UPDATE
SET service_name = EXCLUDED.service_name,
    description = EXCLUDED.description;

INSERT INTO role_permissions (role_code, permission_code) VALUES
    ('OWNER', 'product.manage'),
    ('OWNER', 'customer.manage'),
    ('MANAGER', 'product.manage'),
    ('MANAGER', 'customer.manage')
ON CONFLICT (role_code, permission_code) DO NOTHING;

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('003_more_permissions');
\else
\echo 'auth_db: 003_more_permissions already applied; skipped.'
\endif

COMMIT;
