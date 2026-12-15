-- Migration 004 for inventory_db: stock count sessions and WITHDRAWN adjustment lifecycle (Plan 04 Task 1).
-- Versioned 004 because Phase 1 already applied 003_inventory_alerts_shared_schema.sql.
-- Run manually:
--   psql -U postgres -d inventory_db -v ON_ERROR_STOP=1 -f /db/migrations/inventory_db/004_stock_count_sessions.sql

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_inventory_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '004_stock_count_sessions'
) AS apply_migration \gset

\if :apply_migration

DO $$
DECLARE
    legacy_mode TEXT := COALESCE(NULLIF(btrim(current_setting('ragpos.migration_004_legacy_mode', true)), ''), 'FAIL_ON_SHARED');
    shared_groups INTEGER := 0;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '003_inventory_alerts_shared_schema') THEN
        RAISE EXCEPTION 'inventory_db: 003_inventory_alerts_shared_schema must be applied before 004_stock_count_sessions';
    END IF;

    IF legacy_mode NOT IN ('FAIL_ON_SHARED', 'REMAP') THEN
        RAISE EXCEPTION 'XN-DB-04 preflight blocked: invalid ragpos.migration_004_legacy_mode="%". Allowed values: FAIL_ON_SHARED, REMAP', legacy_mode;
    END IF;

    SELECT COUNT(*) INTO shared_groups
    FROM (
        SELECT count_session_id
        FROM stock_counts
        GROUP BY count_session_id
        HAVING COUNT(*) > 1
    ) s;

    IF legacy_mode = 'FAIL_ON_SHARED' AND shared_groups > 0 THEN
        RAISE EXCEPTION 'XN-DB-04 preflight blocked (default FAIL_ON_SHARED): % shared count_session_id group(s) detected in stock_counts. Clean up shared count_session_id rows manually or rerun explicitly with -c "SET ragpos.migration_004_legacy_mode = ''REMAP''"', shared_groups;
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS stock_count_sessions (
    session_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    legacy_count_session_id uuid,
    tenant_id uuid NOT NULL,
    product_id uuid NOT NULL,
    counted_by uuid NOT NULL,
    status varchar(15) NOT NULL CHECK (status IN ('OPEN', 'COMPLETED', 'CANCELLED', 'EXPIRED')),
    cutoff_on_hand numeric(18,3) NOT NULL CHECK (cutoff_on_hand >= 0),
    cutoff_version bigint NOT NULL CHECK (cutoff_version >= 0),
    opened_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    extension_count smallint NOT NULL DEFAULT 0 CHECK (extension_count BETWEEN 0 AND 2),
    closed_at timestamptz,
    cancelled_by uuid,
    cancel_reason text,
    recount_of_count_id uuid,
    recount_of_adjustment_id uuid,
    source_incident_id uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, session_id),
    UNIQUE (tenant_id, product_id, session_id),
    FOREIGN KEY (tenant_id, product_id)
        REFERENCES inventory_balances (tenant_id, product_id),
    CHECK (expires_at > opened_at),
    CHECK (expires_at <= opened_at + interval '35 minutes'),
    CHECK (status = 'OPEN' OR closed_at IS NOT NULL)
);

-- XN-DB-04 backfill for legacy stock_counts rows (validated above to fail on shared unless explicit REMAP).
DO $$
DECLARE
    legacy_mode TEXT := COALESCE(NULLIF(btrim(current_setting('ragpos.migration_004_legacy_mode', true)), ''), 'FAIL_ON_SHARED');
    shared_groups INTEGER := 0;
    conflict_rows INTEGER := 0;
    rec RECORD;
    base_ts timestamptz;
    new_sid uuid;
BEGIN
    IF legacy_mode NOT IN ('FAIL_ON_SHARED', 'REMAP') THEN
        RAISE EXCEPTION 'XN-DB-04 preflight blocked: invalid ragpos.migration_004_legacy_mode="%"', legacy_mode;
    END IF;

    SELECT COUNT(*) INTO shared_groups
    FROM (
        SELECT count_session_id
        FROM stock_counts
        GROUP BY count_session_id
        HAVING COUNT(*) > 1
    ) s;

    IF legacy_mode = 'FAIL_ON_SHARED' AND shared_groups > 0 THEN
        RAISE EXCEPTION 'XN-DB-04 preflight blocked: % shared count_session_id group(s) detected in stock_counts', shared_groups;
    END IF;

    -- Fail closed if any legacy row collides on session_id with a different (tenant_id, product_id) already in stock_count_sessions
    SELECT COUNT(*) INTO conflict_rows
    FROM stock_counts sc
    JOIN stock_count_sessions s ON s.session_id = sc.count_session_id
    WHERE s.tenant_id IS DISTINCT FROM sc.tenant_id
       OR s.product_id IS DISTINCT FROM sc.product_id;

    IF conflict_rows > 0 THEN
        RAISE EXCEPTION 'XN-DB-04 preflight blocked: % stock_counts rows conflict with existing stock_count_sessions on (tenant_id, product_id)', conflict_rows;
    END IF;

    -- Backfill unique count_session_id rows preserving their exact session_id and recording legacy_count_session_id
    FOR rec IN
        SELECT sc.*
        FROM stock_counts sc
        WHERE NOT EXISTS (
            SELECT 1 FROM stock_count_sessions s
            WHERE s.tenant_id = sc.tenant_id AND s.product_id = sc.product_id AND s.session_id = sc.count_session_id
        )
        AND sc.count_session_id IN (
            SELECT count_session_id FROM stock_counts GROUP BY count_session_id HAVING COUNT(*) = 1
        )
    LOOP
        base_ts := LEAST(rec.counted_at, rec.created_at);
        INSERT INTO stock_count_sessions (
            session_id, legacy_count_session_id, tenant_id, product_id, counted_by, status,
            cutoff_on_hand, cutoff_version, opened_at, expires_at, extension_count, closed_at,
            created_at, updated_at
        ) VALUES (
            rec.count_session_id, rec.count_session_id, rec.tenant_id, rec.product_id, rec.counted_by, 'COMPLETED',
            rec.system_quantity, rec.cutoff_version, base_ts, base_ts + interval '15 minutes', 0, rec.counted_at,
            rec.created_at, rec.counted_at
        );
    END LOOP;

    -- Backfill shared count_session_id rows (same count_session_id across multiple products/tenants)
    -- by allocating distinct session_id per row while preserving legacy_count_session_id.
    FOR rec IN
        SELECT sc.*
        FROM stock_counts sc
        WHERE sc.count_session_id IN (
            SELECT count_session_id FROM stock_counts GROUP BY count_session_id HAVING COUNT(*) > 1
        )
    LOOP
        base_ts := LEAST(rec.counted_at, rec.created_at);
        new_sid := gen_random_uuid();
        INSERT INTO stock_count_sessions (
            session_id, legacy_count_session_id, tenant_id, product_id, counted_by, status,
            cutoff_on_hand, cutoff_version, opened_at, expires_at, extension_count, closed_at,
            created_at, updated_at
        ) VALUES (
            new_sid, rec.count_session_id, rec.tenant_id, rec.product_id, rec.counted_by, 'COMPLETED',
            rec.system_quantity, rec.cutoff_version, base_ts, base_ts + interval '15 minutes', 0, rec.counted_at,
            rec.created_at, rec.counted_at
        );

        UPDATE stock_counts
        SET count_session_id = new_sid
        WHERE count_id = rec.count_id;
    END LOOP;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS stock_count_sessions_open_product_uq
    ON stock_count_sessions (tenant_id, product_id)
    WHERE status = 'OPEN';

CREATE UNIQUE INDEX IF NOT EXISTS stock_count_sessions_open_user_uq
    ON stock_count_sessions (tenant_id, counted_by)
    WHERE status = 'OPEN';

CREATE INDEX IF NOT EXISTS stock_count_sessions_open_expiry_idx
    ON stock_count_sessions (status, expires_at)
    WHERE status = 'OPEN';

ALTER TABLE stock_counts
    ADD COLUMN IF NOT EXISTS reason_code VARCHAR(30),
    ADD COLUMN IF NOT EXISTS recount_of_count_id UUID,
    ADD COLUMN IF NOT EXISTS recount_of_adjustment_id UUID,
    ADD COLUMN IF NOT EXISTS source_incident_id UUID;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.stock_counts'::regclass
          AND conname = 'stock_counts_session_fk'
    ) THEN
        ALTER TABLE stock_counts
            ADD CONSTRAINT stock_counts_session_fk
            FOREIGN KEY (tenant_id, product_id, count_session_id)
            REFERENCES stock_count_sessions (tenant_id, product_id, session_id);
    END IF;
END $$;

ALTER TABLE stock_adjustment_requests
    ADD COLUMN IF NOT EXISTS withdrawn_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS withdraw_reason TEXT;

-- Drop baseline unnamed status/decision checks on stock_adjustment_requests while keeping self-approval & supersedes checks
DO $$
DECLARE
    r RECORD;
    def TEXT;
BEGIN
    FOR r IN
        SELECT conname, oid
        FROM pg_constraint
        WHERE conrelid = 'public.stock_adjustment_requests'::regclass
          AND contype = 'c'
    LOOP
        def := pg_get_constraintdef(r.oid);
        IF (def ILIKE '%APPROVED%' AND def ILIKE '%REJECTED%' AND r.conname NOT IN ('stock_adjustment_requests_status_chk', 'stock_adjustment_requests_decision_chk'))
           OR (def ILIKE '%decided_by IS NOT NULL%' AND def ILIKE '%PENDING%' AND r.conname NOT IN ('stock_adjustment_requests_status_chk', 'stock_adjustment_requests_decision_chk')) THEN
            EXECUTE format('ALTER TABLE stock_adjustment_requests DROP CONSTRAINT %I', r.conname);
        END IF;
    END LOOP;
END $$;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.stock_adjustment_requests'::regclass
          AND conname = 'stock_adjustment_requests_status_chk'
    ) THEN
        ALTER TABLE stock_adjustment_requests
            ADD CONSTRAINT stock_adjustment_requests_status_chk
            CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN'));
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.stock_adjustment_requests'::regclass
          AND conname = 'stock_adjustment_requests_decision_chk'
    ) THEN
        ALTER TABLE stock_adjustment_requests
            ADD CONSTRAINT stock_adjustment_requests_decision_chk
            CHECK (
                (status = 'PENDING')
                OR (status = 'WITHDRAWN' AND withdrawn_at IS NOT NULL AND btrim(COALESCE(withdraw_reason, '')) <> '')
                OR (status IN ('APPROVED', 'REJECTED') AND decided_by IS NOT NULL AND decided_at IS NOT NULL)
            );
    END IF;
END $$;

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('004_stock_count_sessions');

\else
\echo 'inventory_db: 004_stock_count_sessions already applied; skipped.'
\endif

COMMIT;
