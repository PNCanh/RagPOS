-- Migration 003 for inventory_db: align inventory_alerts with shared Phase 1-4 contract (Plan 02 Task 1, D4-08, XN-DESIGN-01).
-- Upgrades databases where 002_inventory_vouchers_and_alerts was already applied while preserving all existing alerts.
-- Run manually:
--   psql -U postgres -d inventory_db -v ON_ERROR_STOP=1 -f /db/migrations/inventory_db/003_inventory_alerts_shared_schema.sql

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_inventory_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '003_inventory_alerts_shared_schema'
) AS apply_migration \gset

\if :apply_migration

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '002_inventory_vouchers_and_alerts') THEN
        RAISE EXCEPTION 'inventory_db: 002_inventory_vouchers_and_alerts must be applied before 003_inventory_alerts_shared_schema';
    END IF;
END $$;

-- 1. Drop legacy narrow alert_type CHECK constraint if present and expand to all 5 planned alert types
DO $$
DECLARE
    chk_name TEXT;
BEGIN
    SELECT conname INTO chk_name
    FROM pg_constraint
    WHERE conrelid = 'public.inventory_alerts'::regclass
      AND contype = 'c'
      AND pg_get_constraintdef(oid) ILIKE '%alert_type%';

    IF chk_name IS NOT NULL THEN
        EXECUTE format('ALTER TABLE inventory_alerts DROP CONSTRAINT %I', chk_name);
    END IF;
END $$;

ALTER TABLE inventory_alerts
    ALTER COLUMN source_operation_id DROP NOT NULL,
    ALTER COLUMN actor_user_id DROP NOT NULL,
    ALTER COLUMN reason_code DROP NOT NULL,
    ADD COLUMN IF NOT EXISTS reference_type VARCHAR(30),
    ADD COLUMN IF NOT EXISTS reference_id UUID,
    ADD COLUMN IF NOT EXISTS title VARCHAR(200),
    ADD COLUMN IF NOT EXISTS payload JSONB,
    ADD COLUMN IF NOT EXISTS acknowledged_by UUID,
    ADD COLUMN IF NOT EXISTS acknowledged_at TIMESTAMPTZ;

-- 2. Backfill existing alerts without losing history
UPDATE inventory_alerts
SET reference_type = COALESCE(reference_type, CASE WHEN voucher_id IS NOT NULL THEN 'VOUCHER' ELSE 'OPERATION' END),
    reference_id = COALESCE(reference_id, voucher_id, source_operation_id, alert_id),
    title = COALESCE(
        title,
        CASE alert_type
            WHEN 'DAMAGE_LOSS_STOCK_OUT' THEN 'Cảnh báo xuất hủy / hư hỏng / mất mát'
            WHEN 'RECONCILIATION_OVERDUE' THEN 'Cảnh báo đối soát tồn kho quá hạn'
            WHEN 'LATE_PAYMENT_AFTER_RELEASE' THEN 'Cảnh báo thanh toán muộn sau nhả giữ chỗ'
            WHEN 'RETURN_DAMAGED' THEN 'Cảnh báo hàng trả về bị hư hỏng'
            WHEN 'RETURN_DISCREPANCY' THEN 'Cảnh báo chênh lệch nhận hàng trả'
            ELSE alert_type
        END
    ),
    payload = COALESCE(payload, summary_payload, '{}'::jsonb),
    acknowledged_by = COALESCE(acknowledged_by, read_by),
    acknowledged_at = COALESCE(acknowledged_at, read_at);

ALTER TABLE inventory_alerts
    ALTER COLUMN reference_type SET NOT NULL,
    ALTER COLUMN reference_id SET NOT NULL,
    ALTER COLUMN title SET NOT NULL,
    ALTER COLUMN payload SET NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.inventory_alerts'::regclass AND conname = 'inventory_alerts_alert_type_chk'
    ) THEN
        ALTER TABLE inventory_alerts
            ADD CONSTRAINT inventory_alerts_alert_type_chk
            CHECK (alert_type IN (
                'DAMAGE_LOSS_STOCK_OUT',
                'RECONCILIATION_OVERDUE',
                'LATE_PAYMENT_AFTER_RELEASE',
                'RETURN_DAMAGED',
                'RETURN_DISCREPANCY'
            ));
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.inventory_alerts'::regclass AND conname = 'inventory_alerts_ref_type_chk'
    ) THEN
        ALTER TABLE inventory_alerts
            ADD CONSTRAINT inventory_alerts_ref_type_chk
            CHECK (reference_type IN ('VOUCHER', 'ORDER', 'RETURN_RECEIPT', 'OPERATION'));
    END IF;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS inventory_alerts_tenant_type_ref_uq
    ON inventory_alerts (tenant_id, alert_type, reference_id);

CREATE INDEX IF NOT EXISTS inventory_alerts_unack_idx
    ON inventory_alerts (tenant_id, created_at DESC)
    WHERE acknowledged_at IS NULL;

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('003_inventory_alerts_shared_schema');

\else
\echo 'inventory_db: 003_inventory_alerts_shared_schema already applied; skipped.'
\endif

COMMIT;
