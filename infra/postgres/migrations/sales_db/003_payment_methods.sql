-- Migration 003 for sales_db: payment method of orders and refund method of returns. DDL lives in sql/05_sales_payment_methods.sql.
-- Run manually:
--   psql -U postgres -d sales_db -v ON_ERROR_STOP=1 -f /db/migrations/sales_db/003_payment_methods.sql

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_sales_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '003_payment_methods'
) AS apply_migration \gset

\if :apply_migration

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '002_order_discount') THEN
        RAISE EXCEPTION 'sales_db: 002_order_discount must be applied before 003_payment_methods';
    END IF;
END $$;

\ir ../../sql/05_sales_payment_methods.sql

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('003_payment_methods');

\else
\echo 'sales_db: 003_payment_methods already applied; skipped.'
\endif

COMMIT;
