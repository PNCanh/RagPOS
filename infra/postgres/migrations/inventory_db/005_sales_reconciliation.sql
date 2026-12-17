-- Migration 005 for inventory_db: Phase 3 sales reservation reconciliation,
-- P15 post-check persistence, and append-only reservation_history trigger (Plan 06 Task 1).
-- Safe for existing/legacy stock_reservations rows (nullable / non-fabricating defaults).
-- Run manually:
--   psql -U postgres -d inventory_db -v ON_ERROR_STOP=1 -f /db/migrations/inventory_db/005_sales_reconciliation.sql

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_inventory_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '005_sales_reconciliation'
) AS apply_migration \gset

\if :apply_migration

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '004_stock_count_sessions') THEN
        RAISE EXCEPTION 'inventory_db: 004_stock_count_sessions must be applied before 005_sales_reconciliation';
    END IF;
END $$;

-- 1. Extend stock_reservations for P15 2-phase price verification & reconciliation tracking
ALTER TABLE stock_reservations
    ADD COLUMN IF NOT EXISTS reserve_operation_id UUID,
    ADD COLUMN IF NOT EXISTS price_verification_status VARCHAR(30) NOT NULL DEFAULT 'VERIFIED',
    ADD COLUMN IF NOT EXISTS expected_price_snapshot JSONB,
    ADD COLUMN IF NOT EXISTS issue_operation_id UUID,
    ADD COLUMN IF NOT EXISTS payment_id UUID,
    ADD COLUMN IF NOT EXISTS release_reason_code VARCHAR(40),
    ADD COLUMN IF NOT EXISTS last_reconciliation_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS next_reconciliation_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS reconciliation_attempts INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS reconciliation_alerted_at TIMESTAMPTZ;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.stock_reservations'::regclass
          AND conname = 'stock_reservations_price_verif_chk'
    ) THEN
        ALTER TABLE stock_reservations
            ADD CONSTRAINT stock_reservations_price_verif_chk
            CHECK (price_verification_status IN (
                'PENDING_POST_CHECK', 'VERIFIED', 'PRICE_MISMATCH_RELEASED'));
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.stock_reservations'::regclass
          AND conname = 'stock_reservations_reconcil_attempts_chk'
    ) THEN
        ALTER TABLE stock_reservations
            ADD CONSTRAINT stock_reservations_reconcil_attempts_chk
            CHECK (reconciliation_attempts >= 0);
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.stock_reservations'::regclass
          AND conname = 'stock_reservations_committed_verified_chk'
    ) THEN
        ALTER TABLE stock_reservations
            ADD CONSTRAINT stock_reservations_committed_verified_chk
            CHECK (status <> 'COMMITTED' OR price_verification_status = 'VERIFIED');
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS stock_reservations_pending_postcheck_idx
    ON stock_reservations (created_at, expires_at)
    WHERE status = 'ACTIVE' AND price_verification_status = 'PENDING_POST_CHECK';

CREATE INDEX IF NOT EXISTS stock_reservations_reconciliation_due_idx
    ON stock_reservations (status, expires_at, next_reconciliation_at)
    WHERE status = 'ACTIVE';

-- 2. Allow 'RESERVATION' reference_type in inventory_alerts for R15/R17 owner alerts
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.inventory_alerts'::regclass
          AND conname = 'inventory_alerts_ref_type_chk'
    ) THEN
        ALTER TABLE inventory_alerts DROP CONSTRAINT inventory_alerts_ref_type_chk;
    END IF;

    ALTER TABLE inventory_alerts
        ADD CONSTRAINT inventory_alerts_ref_type_chk
        CHECK (reference_type IN ('VOUCHER', 'ORDER', 'RESERVATION', 'RETURN_RECEIPT', 'OPERATION'));
END $$;

-- 3. Create reservation_reconciliations audit & check log table (R08, R15, R16, R17, F13)
CREATE TABLE IF NOT EXISTS reservation_reconciliations (
    reconciliation_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    reservation_id UUID NOT NULL,
    order_id UUID NOT NULL,
    trigger_type VARCHAR(30) NOT NULL CHECK (trigger_type IN (
        'EXPIRY_CHECK', 'MANUAL_RECHECK', 'ISSUE_MISMATCH', 'LATE_PAYMENT')),
    outcome VARCHAR(30) NOT NULL CHECK (outcome IN (
        'UNKNOWN', 'CLOSED_UNPAID', 'PAID_CONFIRMED', 'MISMATCH', 'LATE_PAYMENT_ALERTED')),
    detail TEXT,
    requested_by UUID,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, reconciliation_id),
    FOREIGN KEY (tenant_id, reservation_id, order_id)
        REFERENCES stock_reservations (tenant_id, reservation_id, order_id)
);

CREATE INDEX IF NOT EXISTS reservation_reconciliations_res_idx
    ON reservation_reconciliations (tenant_id, reservation_id, occurred_at DESC);

-- 4. Enforce append-only immutability on reservation_history (G4)
CREATE OR REPLACE FUNCTION forbid_reservation_history_mutation()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'reservation_history is append-only (G4): UPDATE and DELETE are forbidden'
        USING ERRCODE = '23514';
END;
$$;

DROP TRIGGER IF EXISTS reservation_history_immutable_trg ON reservation_history;
CREATE TRIGGER reservation_history_immutable_trg
    BEFORE UPDATE OR DELETE ON reservation_history
    FOR EACH ROW
    EXECUTE FUNCTION forbid_reservation_history_mutation();

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('005_sales_reconciliation');

\else
\echo 'inventory_db: 005_sales_reconciliation already applied; skipped.'
\endif

COMMIT;
