-- Migration 003 for product_db: add stable attempt_actor_id for initial stock intents (D3-03, D4-01).
-- Upgrades databases where 002_product_spec_extensions was already applied (with or without attempt_actor_id)
-- as well as clean databases running 001 -> 002 -> 003 sequentially.
-- Run manually:
--   psql -U postgres -d product_db -v ON_ERROR_STOP=1 -f /db/migrations/product_db/003_product_attempt_actor_id.sql

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_product_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '003_product_attempt_actor_id'
) AS apply_migration \gset

\if :apply_migration

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '002_product_spec_extensions') THEN
        RAISE EXCEPTION 'product_db: 002_product_spec_extensions must be applied before 003_product_attempt_actor_id';
    END IF;
END $$;

ALTER TABLE product_initial_stock_intents
    ADD COLUMN IF NOT EXISTS attempt_actor_id UUID;

-- Backfill from actual recorded attempt actor when attempt_version > 1 (latest RETRY_INITIAL_STOCK audit log
-- matching the current attempt_version), otherwise fall back to original created_by. Never fabricate actors.
UPDATE product_initial_stock_intents i
SET attempt_actor_id = COALESCE(
    (
        SELECT l.actor_user_id
        FROM product_change_logs l
        WHERE l.tenant_id = i.tenant_id
          AND l.product_id = i.product_id
          AND l.action = 'RETRY_INITIAL_STOCK'
          AND l.after_data ? 'attemptVersion'
          AND (l.after_data ->> 'attemptVersion')::bigint = i.attempt_version
        ORDER BY l.occurred_at DESC
        LIMIT 1
    ),
    i.created_by
)
WHERE i.attempt_actor_id IS NULL;

DO $$
DECLARE
    missing_count BIGINT;
BEGIN
    SELECT count(*) INTO missing_count
    FROM product_initial_stock_intents
    WHERE attempt_actor_id IS NULL;

    IF missing_count > 0 THEN
        RAISE EXCEPTION 'product_db.product_initial_stock_intents: cannot set attempt_actor_id NOT NULL; % row(s) missing actor', missing_count;
    END IF;
END $$;

ALTER TABLE product_initial_stock_intents
    ALTER COLUMN attempt_actor_id SET NOT NULL;

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('003_product_attempt_actor_id');

\else
\echo 'product_db: 003_product_attempt_actor_id already applied; skipped.'
\endif

COMMIT;
