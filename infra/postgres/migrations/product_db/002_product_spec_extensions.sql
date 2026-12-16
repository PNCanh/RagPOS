-- Migration 002 for product_db: spec extensions (FR-PROD01..08, P01..P16, V2-03, V2-07, V3-05).
-- Run manually against an initialized product_db (after 001_word_5_1_5_2):
--   psql -U postgres -d product_db -v ON_ERROR_STOP=1 -f /db/migrations/product_db/002_product_spec_extensions.sql

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_product_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '002_product_spec_extensions'
) AS apply_migration \gset

\if :apply_migration

-- 1. Local operation_requests table matching infra/postgres/sql/common/operation_requests.sql
CREATE TABLE IF NOT EXISTS operation_requests (
    operation_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    operation_type VARCHAR(60) NOT NULL,
    request_key VARCHAR(128) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    actor_user_id UUID,
    source_service VARCHAR(50),
    status VARCHAR(25) NOT NULL CHECK (status IN ('PROCESSING','SUCCEEDED','FAILED','NEEDS_RECONCILIATION')),
    result_data JSONB,
    error_message TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, operation_type, request_key),
    UNIQUE (tenant_id, operation_id)
);

-- 2. Optimistic locking version and price/status update timestamp on products (FR-PROD04, P15, V2-07)
ALTER TABLE products
    ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    ADD COLUMN IF NOT EXISTS price_updated_at TIMESTAMPTZ NOT NULL DEFAULT now();

-- 3. Per-tenant SKU sequence table + overflow-safe backfill (P01-P03, V2-03)
CREATE TABLE IF NOT EXISTS product_sku_sequences (
    tenant_id UUID PRIMARY KEY,
    last_number BIGINT NOT NULL DEFAULT 0 CHECK (last_number >= 0)
);

INSERT INTO product_sku_sequences (tenant_id, last_number)
SELECT
    tenant_id,
    COALESCE(
        MAX(
            CASE
                WHEN sku ~ '^SP[0-9]{1,18}$' THEN substring(sku FROM 3)::BIGINT
                ELSE NULL
            END
        ),
        0
    ) AS max_number
FROM products
GROUP BY tenant_id
ON CONFLICT (tenant_id) DO UPDATE
SET last_number = GREATEST(product_sku_sequences.last_number, EXCLUDED.last_number);

-- 4. Permanent per-tenant barcode reservation history + backfill from existing products (P04-P05)
CREATE TABLE IF NOT EXISTS product_barcode_history (
    history_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    product_id UUID NOT NULL,
    barcode VARCHAR(80) NOT NULL CHECK (btrim(barcode) <> ''),
    is_current BOOLEAN NOT NULL,
    changed_by UUID NOT NULL,
    changed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, barcode),
    FOREIGN KEY (tenant_id, product_id) REFERENCES products(tenant_id, product_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS product_barcode_history_current_idx
    ON product_barcode_history (tenant_id, product_id)
    WHERE is_current = true;

-- Preserve existing baseline products.modified_by and products.updated_at without fabricating audit fields.
INSERT INTO product_barcode_history (tenant_id, product_id, barcode, is_current, changed_by, changed_at)
SELECT tenant_id, product_id, barcode, true, modified_by, updated_at
FROM products
WHERE barcode IS NOT NULL
ON CONFLICT (tenant_id, barcode) DO NOTHING;

-- 5. Product change audit logs (FR-PROD04, G4)
CREATE TABLE IF NOT EXISTS product_change_logs (
    log_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    product_id UUID NOT NULL,
    action VARCHAR(30) NOT NULL CHECK (btrim(action) <> ''),
    before_data JSONB,
    after_data JSONB,
    actor_user_id UUID NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, product_id) REFERENCES products(tenant_id, product_id)
);

CREATE INDEX IF NOT EXISTS product_change_logs_product_idx
    ON product_change_logs (tenant_id, product_id, occurred_at DESC);

-- 6. Initial stock intent and lease-fenced recovery state (FR-PROD06, P13-P14, V2-02, V3-05)
CREATE TABLE IF NOT EXISTS product_initial_stock_intents (
    product_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    intent_type VARCHAR(30) NOT NULL CHECK (intent_type IN ('ZERO_BALANCE_INIT','POSITIVE_INITIAL_STOCK')),
    create_request_key VARCHAR(128) NOT NULL CHECK (btrim(create_request_key) <> ''),
    stock_in_request_key VARCHAR(128) NOT NULL CHECK (btrim(stock_in_request_key) <> ''),
    attempt_version BIGINT NOT NULL DEFAULT 1 CHECK (attempt_version >= 1),
    initial_quantity NUMERIC(18,3) NOT NULL CHECK (initial_quantity >= 0),
    status VARCHAR(25) NOT NULL CHECK (status IN ('PENDING','RETRY_REQUIRED','SUCCEEDED','FAILED')),
    inventory_voucher_id UUID,
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    lease_token UUID,
    locked_until TIMESTAMPTZ,
    next_retry_at TIMESTAMPTZ,
    last_error_code VARCHAR(60),
    last_error TEXT,
    created_by UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (
        (intent_type = 'ZERO_BALANCE_INIT' AND initial_quantity = 0)
        OR (intent_type = 'POSITIVE_INITIAL_STOCK' AND initial_quantity > 0)
    ),
    UNIQUE (tenant_id, product_id),
    UNIQUE (tenant_id, stock_in_request_key),
    FOREIGN KEY (tenant_id, product_id) REFERENCES products(tenant_id, product_id)
);

CREATE INDEX IF NOT EXISTS product_initial_stock_intents_recovery_idx
    ON product_initial_stock_intents (status, next_retry_at, locked_until);

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('002_product_spec_extensions');

\else
\echo 'product_db: 002_product_spec_extensions already applied; skipped.'
\endif

COMMIT;
