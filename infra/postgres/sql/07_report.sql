-- Reporting Service: Word sections 5.2.8.1-5.2.8.10.
-- Apply after the local inbox_events infrastructure table (section 5.2.10.3).
-- UUIDs and business timestamps are supplied by the owning service.
-- References to Auth, Sales, Payment and Product are logical IDs, never cross-db FKs.

CREATE TABLE report_orders (
    tenant_id UUID NOT NULL,
    order_id UUID NOT NULL,
    order_number VARCHAR(60) NOT NULL,
    completed_at TIMESTAMPTZ NOT NULL,
    total_amount NUMERIC(18,2) NOT NULL CHECK (total_amount >= 0),
    currency CHAR(3) NOT NULL,
    payment_id UUID NOT NULL,
    stock_operation_id UUID NOT NULL,
    source_event_row_id UUID NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (tenant_id, order_id),
    -- The additional candidate key permits a declarative same-currency refund FK.
    UNIQUE (tenant_id, order_id, currency),
    FOREIGN KEY (tenant_id, source_event_row_id)
        REFERENCES inbox_events (tenant_id, event_row_id) ON DELETE RESTRICT
);
CREATE INDEX report_orders_completed_idx ON report_orders (tenant_id, completed_at);
CREATE INDEX report_orders_source_event_idx ON report_orders (tenant_id, source_event_row_id);

CREATE TABLE report_order_items (
    tenant_id UUID NOT NULL,
    order_item_id UUID NOT NULL,
    order_id UUID NOT NULL,
    product_id UUID NOT NULL,
    sku_snapshot VARCHAR(60) NOT NULL,
    product_name_snapshot VARCHAR(200) NOT NULL,
    unit_snapshot VARCHAR(30) NOT NULL,
    quantity NUMERIC(18,3) NOT NULL CHECK (quantity > 0),
    line_total_amount NUMERIC(18,2) NOT NULL CHECK (line_total_amount >= 0),
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (tenant_id, order_item_id),
    UNIQUE (tenant_id, order_id, order_item_id),
    FOREIGN KEY (tenant_id, order_id)
        REFERENCES report_orders (tenant_id, order_id) ON DELETE RESTRICT
);
CREATE INDEX report_order_items_product_idx ON report_order_items (tenant_id, product_id);

CREATE TABLE report_refunds (
    tenant_id UUID NOT NULL,
    refund_id UUID NOT NULL,
    order_id UUID NOT NULL,
    refunded_at TIMESTAMPTZ NOT NULL,
    amount NUMERIC(18,2) NOT NULL CHECK (amount > 0),
    currency CHAR(3) NOT NULL,
    allocated_amount NUMERIC(18,2) NOT NULL DEFAULT 0 CHECK (allocated_amount >= 0),
    unallocated_amount NUMERIC(18,2)
        GENERATED ALWAYS AS (amount - allocated_amount) STORED,
    source_event_row_id UUID NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (tenant_id, refund_id),
    UNIQUE (tenant_id, refund_id, order_id),
    CHECK (allocated_amount <= amount),
    FOREIGN KEY (tenant_id, order_id)
        REFERENCES report_orders (tenant_id, order_id) ON DELETE RESTRICT,
    FOREIGN KEY (tenant_id, order_id, currency)
        REFERENCES report_orders (tenant_id, order_id, currency) ON DELETE RESTRICT,
    FOREIGN KEY (tenant_id, source_event_row_id)
        REFERENCES inbox_events (tenant_id, event_row_id) ON DELETE RESTRICT
);
CREATE INDEX report_refunds_refunded_idx ON report_refunds (tenant_id, refunded_at);
CREATE INDEX report_refunds_order_idx ON report_refunds (tenant_id, order_id);
CREATE INDEX report_refunds_source_event_idx ON report_refunds (tenant_id, source_event_row_id);
-- An out-of-order refund stays WAITING_REFERENCE in inbox_events until its order exists.
-- The service locks the parent order while checking cumulative refunds <= total_amount.

CREATE TABLE report_refund_items (
    tenant_id UUID NOT NULL,
    refund_id UUID NOT NULL,
    order_item_id UUID NOT NULL,
    order_id UUID NOT NULL,
    returned_quantity NUMERIC(18,3) NOT NULL DEFAULT 0 CHECK (returned_quantity >= 0),
    allocated_amount NUMERIC(18,2) NOT NULL CHECK (allocated_amount > 0),
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (tenant_id, refund_id, order_item_id),
    FOREIGN KEY (tenant_id, refund_id, order_id)
        REFERENCES report_refunds (tenant_id, refund_id, order_id) ON DELETE RESTRICT,
    FOREIGN KEY (tenant_id, order_id, order_item_id)
        REFERENCES report_order_items (tenant_id, order_id, order_item_id) ON DELETE RESTRICT
);
CREATE INDEX report_refund_items_order_item_idx
    ON report_refund_items (tenant_id, order_id, order_item_id);
-- Resolve product/unit by a local JOIN to report_order_items. A late allocation
-- affects the original refunded_at product period, not order revenue a second time.

CREATE TABLE daily_revenue (
    tenant_id UUID NOT NULL,
    report_date DATE NOT NULL,
    time_zone VARCHAR(64) NOT NULL,
    currency CHAR(3) NOT NULL,
    sales_amount NUMERIC(18,2) NOT NULL DEFAULT 0 CHECK (sales_amount >= 0),
    refund_amount NUMERIC(18,2) NOT NULL DEFAULT 0 CHECK (refund_amount >= 0),
    net_amount NUMERIC(18,2)
        GENERATED ALWAYS AS (sales_amount - refund_amount) STORED,
    completed_order_count BIGINT NOT NULL DEFAULT 0 CHECK (completed_order_count >= 0),
    data_version BIGINT NOT NULL CHECK (data_version >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, report_date, time_zone, currency)
);
-- net_amount may be negative. Count distinct completed order_id values; a later
-- refund does not rewrite the original day's sales_amount or completed_order_count.

CREATE TABLE daily_product_revenue (
    tenant_id UUID NOT NULL,
    report_date DATE NOT NULL,
    time_zone VARCHAR(64) NOT NULL,
    currency CHAR(3) NOT NULL,
    product_id UUID NOT NULL,
    unit_code VARCHAR(30) NOT NULL,
    sold_quantity NUMERIC(18,3) NOT NULL DEFAULT 0 CHECK (sold_quantity >= 0),
    returned_quantity NUMERIC(18,3) NOT NULL DEFAULT 0 CHECK (returned_quantity >= 0),
    net_quantity NUMERIC(18,3)
        GENERATED ALWAYS AS (sold_quantity - returned_quantity) STORED,
    sales_amount NUMERIC(18,2) NOT NULL DEFAULT 0 CHECK (sales_amount >= 0),
    refund_amount NUMERIC(18,2) NOT NULL DEFAULT 0 CHECK (refund_amount >= 0),
    net_amount NUMERIC(18,2)
        GENERATED ALWAYS AS (sales_amount - refund_amount) STORED,
    data_version BIGINT NOT NULL CHECK (data_version >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, report_date, time_zone, currency, product_id)
);
CREATE INDEX daily_product_revenue_product_idx
    ON daily_product_revenue (tenant_id, product_id, report_date);
-- No product FK: these rows aggregate many historic sales lines. Both net values
-- may be negative. The service must keep unit_code stable or explicitly convert.

CREATE TABLE report_snapshots (
    snapshot_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    report_type VARCHAR(15) NOT NULL CHECK (report_type IN ('TIME', 'PRODUCT')),
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    time_zone VARCHAR(64) NOT NULL,
    currency CHAR(3) NOT NULL,
    filters JSONB NOT NULL,
    data_version BIGINT NOT NULL CHECK (data_version >= 0),
    result_data JSONB NOT NULL,
    data_updated_at TIMESTAMPTZ,
    sync_status VARCHAR(15) NOT NULL CHECK (sync_status IN ('READY', 'PARTIAL', 'ERROR')),
    created_by UUID NOT NULL,
    expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, snapshot_id),
    CHECK (start_date <= end_date)
);
CREATE INDEX report_snapshots_created_idx ON report_snapshots (tenant_id, created_at);
-- Insert only fully assembled snapshots from one consistent read transaction.
-- A new filter/result/version requires a new snapshot_id; expiry deletion is a
-- separate retention decision and is still restricted while referenced by exports.
CREATE FUNCTION reject_report_snapshot_update() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'report_snapshots are immutable; create a new snapshot_id'
        USING ERRCODE = 'check_violation';
END;
$$;
CREATE TRIGGER report_snapshots_immutable
    BEFORE UPDATE ON report_snapshots
    FOR EACH ROW EXECUTE FUNCTION reject_report_snapshot_update();

CREATE TABLE report_exports (
    export_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    snapshot_id UUID NOT NULL,
    request_key VARCHAR(128) NOT NULL,
    requested_by UUID NOT NULL,
    status VARCHAR(15) NOT NULL CHECK (status IN ('PENDING', 'READY', 'FAILED')),
    file_format VARCHAR(10) NOT NULL CHECK (file_format = 'CSV'),
    file_name VARCHAR(200),
    storage_reference TEXT,
    error_message TEXT,
    completed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, request_key),
    UNIQUE (tenant_id, export_id),
    FOREIGN KEY (tenant_id, snapshot_id)
        REFERENCES report_snapshots (tenant_id, snapshot_id) ON DELETE RESTRICT
);
CREATE INDEX report_exports_snapshot_idx ON report_exports (tenant_id, snapshot_id);
-- Authorize export independently; READY confirms file creation, not local download.

CREATE TABLE reconciliation_runs (
    run_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    status VARCHAR(15) NOT NULL CHECK (status IN ('RUNNING', 'COMPLETED', 'PARTIAL', 'FAILED')),
    from_cursors JSONB NOT NULL,
    safe_to_cursors JSONB,
    added_order_count INTEGER NOT NULL DEFAULT 0 CHECK (added_order_count >= 0),
    added_refund_count INTEGER NOT NULL DEFAULT 0 CHECK (added_refund_count >= 0),
    unresolved_count INTEGER NOT NULL DEFAULT 0 CHECK (unresolved_count >= 0),
    error_details JSONB,
    started_at TIMESTAMPTZ NOT NULL,
    finished_at TIMESTAMPTZ,
    UNIQUE (tenant_id, run_id)
);
CREATE INDEX reconciliation_runs_started_idx ON reconciliation_runs (tenant_id, started_at);

CREATE TABLE report_sync_state (
    tenant_id UUID PRIMARY KEY,
    time_zone VARCHAR(64) NOT NULL,
    currency CHAR(3) NOT NULL,
    data_version BIGINT NOT NULL DEFAULT 0 CHECK (data_version >= 0),
    sync_status VARCHAR(15) NOT NULL CHECK (sync_status IN ('READY', 'PARTIAL', 'SYNCING', 'ERROR')),
    last_data_applied_at TIMESTAMPTZ,
    last_successful_reconcile_at TIMESTAMPTZ,
    safe_source_cursors JSONB,
    last_run_id UUID,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, last_run_id)
        REFERENCES reconciliation_runs (tenant_id, run_id) ON DELETE RESTRICT
);
-- No FK from historical snapshot.data_version to this mutable current version.
-- Apply inbox status, facts, daily aggregates and data_version in one transaction.
-- Do not advance a safe cursor past pending/conflicting work or mark READY while
-- known unresolved data remains in the tracked scope. Rebuild after timezone changes.
