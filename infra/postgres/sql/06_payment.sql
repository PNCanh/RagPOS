-- RagPOS 5.2.6: Payment owns verified collections, refunds and provider messages.
-- Sales and Auth identifiers are logical references, never cross-database FKs.

CREATE TABLE payments (
    payment_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    order_id UUID NOT NULL,
    initiated_by UUID NOT NULL,
    confirmed_by UUID,
    method VARCHAR(10) NOT NULL CHECK (method IN ('CASH','QR')),
    status VARCHAR(20) NOT NULL CHECK (status IN (
        'PENDING','SUCCEEDED','FAILED','EXPIRED','REFUND_PENDING','REFUNDED')),
    amount NUMERIC(18,2) NOT NULL CHECK (amount >= 0),
    currency CHAR(3) NOT NULL,
    cash_received NUMERIC(18,2) CHECK (cash_received >= 0),
    cash_change NUMERIC(18,2) GENERATED ALWAYS AS (cash_received - amount) STORED,
    provider_name VARCHAR(60),
    provider_transaction_id VARCHAR(150),
    qr_payload TEXT,
    expires_at TIMESTAMPTZ,
    paid_at TIMESTAMPTZ,
    refunded_amount NUMERIC(18,2) NOT NULL DEFAULT 0 CHECK (refunded_amount >= 0),
    refund_reserved_amount NUMERIC(18,2) NOT NULL DEFAULT 0 CHECK (refund_reserved_amount >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (provider_name, provider_transaction_id),
    UNIQUE (tenant_id, payment_id, order_id),
    UNIQUE (tenant_id, payment_id),
    CONSTRAINT payments_refund_limit CHECK (refunded_amount + refund_reserved_amount <= amount),
    CONSTRAINT payments_cash_confirmation CHECK (
        method <> 'CASH'
        OR (paid_at IS NULL AND status NOT IN ('SUCCEEDED','REFUND_PENDING','REFUNDED'))
        OR (cash_received IS NOT NULL AND cash_received >= amount AND confirmed_by IS NOT NULL))
);
-- MVP assumption from 5.2.6.1: one successfully collected payment per order.
-- Keep paid_at after refund so a refunded order cannot be charged again.
CREATE UNIQUE INDEX payments_one_paid_per_order_uq
    ON payments (tenant_id, order_id) WHERE paid_at IS NOT NULL;
CREATE INDEX payments_order_idx ON payments (tenant_id, order_id);
CREATE INDEX payments_tenant_status_idx ON payments (tenant_id, status);

CREATE TABLE refunds (
    refund_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    payment_id UUID NOT NULL,
    order_id UUID NOT NULL,
    return_id UUID,
    status VARCHAR(15) NOT NULL CHECK (status IN ('PENDING','SUCCEEDED','FAILED','CANCELLED')),
    amount NUMERIC(18,2) NOT NULL CHECK (amount > 0),
    currency CHAR(3) NOT NULL,
    reason TEXT NOT NULL,
    provider_name VARCHAR(60),
    provider_refund_id VARCHAR(150),
    requested_by UUID NOT NULL,
    refunded_at TIMESTAMPTZ,
    allocation_status VARCHAR(15) NOT NULL CHECK (allocation_status IN ('NONE','PARTIAL','COMPLETE')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, refund_id, order_id),
    UNIQUE (tenant_id, payment_id, refund_id),
    UNIQUE (provider_name, provider_refund_id),
    UNIQUE (tenant_id, refund_id),
    FOREIGN KEY (tenant_id, payment_id, order_id)
        REFERENCES payments (tenant_id, payment_id, order_id),
    CONSTRAINT refunds_success_timestamp CHECK (status <> 'SUCCEEDED' OR refunded_at IS NOT NULL)
);
-- MVP assumption from 5.2.6.2: retries of a return use the same refund_id.
CREATE UNIQUE INDEX refunds_one_per_return_uq
    ON refunds (tenant_id, return_id) WHERE return_id IS NOT NULL;
CREATE INDEX refunds_payment_idx ON refunds (tenant_id, payment_id, order_id);

CREATE TABLE refund_items (
    refund_item_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    refund_id UUID NOT NULL,
    order_id UUID NOT NULL,
    order_item_id UUID NOT NULL,
    return_item_id UUID,
    product_id UUID NOT NULL,
    returned_quantity NUMERIC(18,3) NOT NULL DEFAULT 0 CHECK (returned_quantity >= 0),
    allocated_amount NUMERIC(18,2) NOT NULL CHECK (allocated_amount > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, refund_id, order_item_id),
    UNIQUE (tenant_id, refund_item_id),
    FOREIGN KEY (tenant_id, refund_id, order_id)
        REFERENCES refunds (tenant_id, refund_id, order_id)
);

CREATE TABLE payment_notifications (
    notification_id UUID PRIMARY KEY,
    tenant_id UUID,
    payment_id UUID,
    refund_id UUID,
    provider_name VARCHAR(60) NOT NULL,
    provider_event_id VARCHAR(150),
    notification_type VARCHAR(20) NOT NULL CHECK (notification_type IN ('PAYMENT_RESULT','REFUND_RESULT')),
    verified BOOLEAN NOT NULL DEFAULT false,
    processing_status VARCHAR(15) NOT NULL CHECK (processing_status IN ('RECEIVED','APPLIED','REJECTED','ERROR')),
    payload JSONB NOT NULL,
    error_message TEXT,
    received_at TIMESTAMPTZ NOT NULL,
    processed_at TIMESTAMPTZ,
    UNIQUE (provider_name, provider_event_id),
    UNIQUE (tenant_id, notification_id),
    FOREIGN KEY (tenant_id, payment_id) REFERENCES payments (tenant_id, payment_id),
    FOREIGN KEY (tenant_id, payment_id, refund_id)
        REFERENCES refunds (tenant_id, payment_id, refund_id),
    CONSTRAINT notifications_payment_tenant CHECK (payment_id IS NULL OR tenant_id IS NOT NULL),
    CONSTRAINT notifications_refund_payment CHECK (
        refund_id IS NULL OR (payment_id IS NOT NULL AND tenant_id IS NOT NULL))
);
CREATE INDEX notifications_payment_idx ON payment_notifications (tenant_id, payment_id);
CREATE INDEX notifications_refund_idx ON payment_notifications (tenant_id, payment_id, refund_id);
CREATE INDEX notifications_processing_idx ON payment_notifications (processing_status, received_at);

-- Service transaction responsibilities:
-- * Verify provider signatures and trusted provider transaction identity, using
--   business keys even when provider_event_id is NULL; callbacks are untrusted.
-- * Lock the payment while reserving/refunding money; update refunds, payments,
--   operation_requests and outbox_events in the same transaction.
-- * Verify refund currency equals payment currency and sum allocations when
--   allocation_status = COMPLETE; authenticated Sales supplies EXT line data.
-- * Keep paid_at immutable and do not release reserved refunds on timeout alone.
-- * State transitions/zero-value policy require the POS/Payment service contract.
