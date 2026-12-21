-- Migration 002 for sales_db: discount on the whole order (app-fix T04). DDL lives in sql/05_sales_order_discount.sql.
-- Existing rows keep their amounts: order_discount_share defaults to 0, so line_total_amount is unchanged.
-- Run manually:
--   psql -U postgres -d sales_db -v ON_ERROR_STOP=1 -f /db/migrations/sales_db/002_order_discount.sql

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_sales_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '002_order_discount'
) AS apply_migration \gset

\if :apply_migration

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '001_word_5_1_5_2') THEN
        RAISE EXCEPTION 'sales_db: baseline 001_word_5_1_5_2 must be applied before 002_order_discount';
    END IF;
END $$;

\ir ../../sql/05_sales_order_discount.sql

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('002_order_discount');

\else
\echo 'sales_db: 002_order_discount already applied; skipped.'
\endif

COMMIT;
