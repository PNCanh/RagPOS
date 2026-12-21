-- RagPOS 5.2.5: Sales owns orders, snapshots of sold lines, returns and history.
-- Auth/Product/Customer/Payment/Inventory identifiers are logical references only.
-- UUIDs are supplied by the owning service. updated_at is service-maintained.

CREATE TABLE orders (
    order_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    order_number VARCHAR(60) NOT NULL,
    customer_id UUID,
    created_by UUID NOT NULL,
    status VARCHAR(30) NOT NULL CHECK (status IN (
        'DRAFT', 'AWAITING_PAYMENT', 'PAID_PENDING_STOCK', 'COMPLETED',
        'CANCELLED', 'RETURN_PROCESSING', 'PARTIALLY_RETURNED', 'RETURNED')),
    gross_amount NUMERIC(18,2) NOT NULL CHECK (gross_amount >= 0),
    discount_amount NUMERIC(18,2) NOT NULL CHECK (discount_amount >= 0),
    total_amount NUMERIC(18,2) GENERATED ALWAYS AS
        (gross_amount - discount_amount) STORED,
    currency CHAR(3) NOT NULL,
    payment_id UUID,
    reservation_id UUID,
    stock_operation_id UUID,
    confirmed_at TIMESTAMPTZ,
    paid_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    cancelled_at TIMESTAMPTZ,
    cancellation_reason TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, order_number),
    UNIQUE (tenant_id, order_id),
    CONSTRAINT orders_discount_within_gross CHECK (discount_amount <= gross_amount),
    CONSTRAINT orders_completion_evidence CHECK (
        status NOT IN ('COMPLETED','RETURN_PROCESSING','PARTIALLY_RETURNED','RETURNED')
        OR (paid_at IS NOT NULL AND completed_at IS NOT NULL
            AND payment_id IS NOT NULL AND stock_operation_id IS NOT NULL))
);
CREATE INDEX orders_tenant_created_idx ON orders (tenant_id, created_at);
CREATE INDEX orders_tenant_status_idx ON orders (tenant_id, status);

CREATE TABLE order_items (
    order_item_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    order_id UUID NOT NULL,
    product_id UUID NOT NULL,
    sku_snapshot VARCHAR(60) NOT NULL,
    product_name_snapshot VARCHAR(200) NOT NULL,
    unit_snapshot VARCHAR(30) NOT NULL,
    quantity_scale_snapshot SMALLINT NOT NULL CHECK (quantity_scale_snapshot BETWEEN 0 AND 3),
    product_version_snapshot BIGINT,
    quantity NUMERIC(18,3) NOT NULL CHECK (quantity > 0),
    unit_price NUMERIC(18,2) NOT NULL CHECK (unit_price >= 0),
    gross_line_amount NUMERIC(18,2) NOT NULL CHECK (gross_line_amount >= 0),
    line_discount_amount NUMERIC(18,2) NOT NULL CHECK (line_discount_amount >= 0),
    line_total_amount NUMERIC(18,2) GENERATED ALWAYS AS
        (gross_line_amount - line_discount_amount) STORED,
    stock_transaction_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, order_id, order_item_id),
    UNIQUE (tenant_id, order_id, product_id),
    UNIQUE (tenant_id, order_item_id),
    FOREIGN KEY (tenant_id, order_id) REFERENCES orders (tenant_id, order_id),
    CONSTRAINT order_items_discount_within_gross CHECK (line_discount_amount <= gross_line_amount)
);

CREATE TABLE return_requests (
    return_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    order_id UUID NOT NULL,
    status VARCHAR(25) NOT NULL CHECK (status IN (
        'REQUESTED','APPROVED','REJECTED','PROCESSING','COMPLETED')),
    reason TEXT NOT NULL,
    refund_amount NUMERIC(18,2) NOT NULL CHECK (refund_amount >= 0),
    refund_id UUID,
    refund_status VARCHAR(20) NOT NULL CHECK (refund_status IN ('NONE','PENDING','SUCCEEDED','FAILED')),
    stock_return_status VARCHAR(20) NOT NULL CHECK (stock_return_status IN (
        'NOT_REQUIRED','PENDING','PARTIAL','RECEIVED')),
    requested_by UUID NOT NULL,
    approved_by UUID,
    decided_at TIMESTAMPTZ,
    decision_reason TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, return_id, order_id),
    UNIQUE (tenant_id, return_id),
    FOREIGN KEY (tenant_id, order_id) REFERENCES orders (tenant_id, order_id)
);
CREATE INDEX return_requests_order_idx ON return_requests (tenant_id, order_id);

CREATE TABLE return_items (
    return_item_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    return_id UUID NOT NULL,
    order_id UUID NOT NULL,
    order_item_id UUID NOT NULL,
    requested_quantity NUMERIC(18,3) NOT NULL CHECK (requested_quantity > 0),
    approved_quantity NUMERIC(18,3) NOT NULL DEFAULT 0 CHECK (approved_quantity >= 0),
    approved_refund_amount NUMERIC(18,2) NOT NULL DEFAULT 0 CHECK (approved_refund_amount >= 0),
    received_quantity NUMERIC(18,3) NOT NULL DEFAULT 0 CHECK (received_quantity >= 0),
    refunded_quantity NUMERIC(18,3) NOT NULL DEFAULT 0 CHECK (refunded_quantity >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, return_id, order_item_id),
    UNIQUE (tenant_id, return_item_id),
    FOREIGN KEY (tenant_id, return_id, order_id)
        REFERENCES return_requests (tenant_id, return_id, order_id),
    FOREIGN KEY (tenant_id, order_id, order_item_id)
        REFERENCES order_items (tenant_id, order_id, order_item_id),
    CHECK (approved_quantity <= requested_quantity),
    CHECK (received_quantity <= approved_quantity),
    CHECK (refunded_quantity <= approved_quantity)
);
CREATE INDEX return_items_original_line_idx ON return_items (tenant_id, order_id, order_item_id);

CREATE TABLE order_history (
    history_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    order_id UUID NOT NULL,
    action VARCHAR(50) NOT NULL,
    old_status VARCHAR(30) CHECK (old_status IN (
        'DRAFT','AWAITING_PAYMENT','PAID_PENDING_STOCK','COMPLETED',
        'CANCELLED','RETURN_PROCESSING','PARTIALLY_RETURNED','RETURNED')),
    new_status VARCHAR(30) NOT NULL CHECK (new_status IN (
        'DRAFT','AWAITING_PAYMENT','PAID_PENDING_STOCK','COMPLETED',
        'CANCELLED','RETURN_PROCESSING','PARTIALLY_RETURNED','RETURNED')),
    actor_user_id UUID,
    source_service VARCHAR(50),
    details JSONB,
    occurred_at TIMESTAMPTZ NOT NULL,
    UNIQUE (tenant_id, history_id),
    FOREIGN KEY (tenant_id, order_id) REFERENCES orders (tenant_id, order_id)
);
CREATE INDEX order_history_order_time_idx ON order_history (tenant_id, order_id, occurred_at);

-- History is append-only. Record it in the same transaction as the order change.
CREATE OR REPLACE FUNCTION reject_order_history_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'order_history is append-only' USING ERRCODE = '23514';
END;
$$;
DROP TRIGGER IF EXISTS order_history_immutable ON order_history;
CREATE TRIGGER order_history_immutable BEFORE UPDATE OR DELETE ON order_history
    FOR EACH ROW EXECUTE FUNCTION reject_order_history_mutation();

-- Service transaction responsibilities (not expressible as single-row CHECKs):
-- * Verify totals of order_items before confirming/completing an order.
-- * Authenticate all EXT references through service APIs/events.
-- * Accept returns only for orders that have completed, and lock original lines
--   while checking cumulative approved/pending return quantities across requests.
-- * Keep completion evidence immutable after sale; advance statuses explicitly.
-- * Persist operation_requests and outbox_events atomically with business changes.
