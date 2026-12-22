-- Migration 002 for reporting_db: cash / transfer split of report facts. DDL lives in sql/07_report_payment_methods.sql.
-- Run manually:
--   psql -U postgres -d reporting_db -v ON_ERROR_STOP=1 -f /db/migrations/reporting_db/002_payment_methods.sql

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_report_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '002_payment_methods'
) AS apply_migration \gset

\if :apply_migration

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '001_word_5_1_5_2') THEN
        RAISE EXCEPTION 'reporting_db: 001_word_5_1_5_2 must be applied before 002_payment_methods';
    END IF;
END $$;

\ir ../../sql/07_report_payment_methods.sql

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('002_payment_methods');

\else
\echo 'reporting_db: 002_payment_methods already applied; skipped.'
\endif

COMMIT;
