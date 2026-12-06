-- Migration 002 for sales_db: per-tenant basic discount policy (SRS FR-POS04, decisions.md).
-- Applied automatically by initdb/10-ragpos.sh on a fresh volume; for an existing volume run:
--   psql -U postgres -d sales_db -v ON_ERROR_STOP=1 -f /db/migrations/sales_db/002_discount_policies.sql

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_sales_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '002_discount_policies'
) AS apply_migration \gset

\if :apply_migration
CREATE TABLE discount_policies (
    tenant_id UUID PRIMARY KEY,
    max_percent NUMERIC(5,2) NOT NULL DEFAULT 0 CHECK (max_percent >= 0 AND max_percent <= 100),
    max_amount NUMERIC(18,2) CHECK (max_amount IS NULL OR max_amount >= 0),
    updated_by UUID NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
COMMENT ON TABLE discount_policies IS
    'Owner-configured cap for order-level discounts: percent of gross and optional absolute amount. No row means no discount allowed.';

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('002_discount_policies');
\else
\echo 'sales_db: 002_discount_policies already applied; skipped.'
\endif

COMMIT;
