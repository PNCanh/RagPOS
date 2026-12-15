-- Migration 002 for inventory_db: vouchers, initial stock guard, threshold history, compensation guard,
-- owner alerts, and ledger immutability (Plan 02 Task 1, FR-INV01..03, FR-INV06..07, K01..K18, XN-DESIGN-01, XN-DESIGN-02).
-- Run manually against an initialized inventory_db (after 001_word_5_1_5_2):
--   psql -U postgres -d inventory_db -v ON_ERROR_STOP=1 -f /db/migrations/inventory_db/002_inventory_vouchers_and_alerts.sql

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_inventory_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '002_inventory_vouchers_and_alerts'
) AS apply_migration \gset

\if :apply_migration

-- 1. Sequence for stock voucher codes (stays outside BASE TABLE count -> exact 14 public tables)
CREATE SEQUENCE IF NOT EXISTS stock_voucher_code_seq START WITH 1 INCREMENT BY 1 NO MINVALUE NO MAXVALUE CACHE 1;

-- 2. Stock vouchers for INITIAL_STOCK, STOCK_IN, and STOCK_OUT (K01-K09, FR-PROD06)
CREATE TABLE IF NOT EXISTS stock_vouchers (
    voucher_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    voucher_code VARCHAR(40) NOT NULL CHECK (btrim(voucher_code) <> ''),
    voucher_type VARCHAR(20) NOT NULL CHECK (voucher_type IN ('INITIAL_STOCK','STOCK_IN','STOCK_OUT')),
    reason_code VARCHAR(40) NOT NULL CHECK (btrim(reason_code) <> ''),
    reason_detail VARCHAR(500),
    source_name VARCHAR(200),
    note TEXT,
    operation_id UUID NOT NULL,
    request_key VARCHAR(128) NOT NULL CHECK (btrim(request_key) <> ''),
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, voucher_id),
    UNIQUE (tenant_id, voucher_code),
    UNIQUE (tenant_id, operation_id),
    FOREIGN KEY (tenant_id, operation_id) REFERENCES operation_requests(tenant_id, operation_id)
);

CREATE INDEX IF NOT EXISTS stock_vouchers_tenant_created_idx
    ON stock_vouchers (tenant_id, created_at DESC);

-- 3. Threshold change audit history (FR-INV06, K15-K17, G4)
CREATE TABLE IF NOT EXISTS inventory_threshold_history (
    history_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    product_id UUID NOT NULL,
    previous_minimum NUMERIC(18,3) CHECK (previous_minimum IS NULL OR previous_minimum >= 0),
    new_minimum NUMERIC(18,3) CHECK (new_minimum IS NULL OR new_minimum >= 0),
    changed_by UUID NOT NULL,
    operation_id UUID NOT NULL,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, product_id) REFERENCES inventory_balances(tenant_id, product_id),
    FOREIGN KEY (tenant_id, operation_id) REFERENCES operation_requests(tenant_id, operation_id)
);

CREATE INDEX IF NOT EXISTS inventory_threshold_history_product_idx
    ON inventory_threshold_history (tenant_id, product_id, changed_at DESC);

-- 4. Durable owner alerts (K08, XN-DESIGN-01)
CREATE TABLE IF NOT EXISTS inventory_alerts (
    alert_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    alert_type VARCHAR(40) NOT NULL CHECK (alert_type IN ('DAMAGE_LOSS_STOCK_OUT')),
    voucher_id UUID,
    source_operation_id UUID NOT NULL,
    actor_user_id UUID NOT NULL,
    reason_code VARCHAR(40) NOT NULL CHECK (btrim(reason_code) <> ''),
    summary_payload JSONB NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'UNREAD' CHECK (status IN ('UNREAD','READ','ACKNOWLEDGED')),
    read_at TIMESTAMPTZ,
    read_by UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, alert_type, source_operation_id),
    FOREIGN KEY (tenant_id, voucher_id) REFERENCES stock_vouchers(tenant_id, voucher_id),
    FOREIGN KEY (tenant_id, source_operation_id) REFERENCES operation_requests(tenant_id, operation_id)
);

CREATE INDEX IF NOT EXISTS inventory_alerts_owner_poll_idx
    ON inventory_alerts (tenant_id, status, created_at DESC);

-- 5. Extend stock_transactions for vouchers, initial stock uniqueness, and single-compensation guard (XN-DESIGN-02)
ALTER TABLE stock_transactions
    ADD COLUMN IF NOT EXISTS voucher_id UUID,
    ADD COLUMN IF NOT EXISTS is_initial_stock BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS reason_code VARCHAR(40),
    ADD COLUMN IF NOT EXISTS reason_detail VARCHAR(500),
    ADD COLUMN IF NOT EXISTS compensated_transaction_id UUID;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'stock_transactions_voucher_fk') THEN
        ALTER TABLE stock_transactions
            ADD CONSTRAINT stock_transactions_voucher_fk
            FOREIGN KEY (tenant_id, voucher_id) REFERENCES stock_vouchers(tenant_id, voucher_id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'stock_transactions_compensated_fk') THEN
        ALTER TABLE stock_transactions
            ADD CONSTRAINT stock_transactions_compensated_fk
            FOREIGN KEY (tenant_id, compensated_transaction_id) REFERENCES stock_transactions(tenant_id, transaction_id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'stock_transactions_comp_guard_chk') THEN
        ALTER TABLE stock_transactions
            ADD CONSTRAINT stock_transactions_comp_guard_chk
            CHECK (compensated_transaction_id IS NULL OR (compensated_transaction_id <> transaction_id AND NOT is_initial_stock));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'stock_transactions_initial_stock_chk') THEN
        ALTER TABLE stock_transactions
            ADD CONSTRAINT stock_transactions_initial_stock_chk
            CHECK (NOT is_initial_stock OR (movement_type = 'STOCK_IN' AND quantity_delta > 0));
    END IF;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS stock_transactions_initial_stock_uq
    ON stock_transactions (tenant_id, product_id)
    WHERE is_initial_stock = true;

CREATE UNIQUE INDEX IF NOT EXISTS stock_transactions_compensation_uq
    ON stock_transactions (tenant_id, compensated_transaction_id)
    WHERE compensated_transaction_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS stock_transactions_voucher_product_uq
    ON stock_transactions (tenant_id, voucher_id, product_id)
    WHERE voucher_id IS NOT NULL AND compensated_transaction_id IS NULL;

-- 6. Ledger immutability trigger on stock_transactions (K18, G4)
CREATE OR REPLACE FUNCTION prevent_stock_transaction_mutation()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'stock_transactions is append-only (K18, G4); UPDATE and DELETE are forbidden';
END;
$$;

DROP TRIGGER IF EXISTS stock_transactions_immutable_trg ON stock_transactions;
CREATE TRIGGER stock_transactions_immutable_trg
    BEFORE UPDATE OR DELETE ON stock_transactions
    FOR EACH ROW
    EXECUTE FUNCTION prevent_stock_transaction_mutation();

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('002_inventory_vouchers_and_alerts');

\else
\echo 'inventory_db: 002_inventory_vouchers_and_alerts already applied; skipped.'
\endif

COMMIT;
