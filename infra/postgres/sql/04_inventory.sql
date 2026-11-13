-- Inventory Service: Word sections 5.2.7 and 5.2.10.
-- operation_requests is created locally by the common infrastructure migration.
-- EXT identifiers are verified by authenticated service contracts, never cross-database FKs.
CREATE TABLE inventory_balances (
    tenant_id uuid NOT NULL,
    product_id uuid NOT NULL,
    unit_code varchar(30) NOT NULL,
    quantity_scale smallint NOT NULL CHECK (quantity_scale BETWEEN 0 AND 3),
    on_hand_quantity numeric(18,3) NOT NULL DEFAULT 0 CHECK (on_hand_quantity >= 0),
    reserved_quantity numeric(18,3) NOT NULL DEFAULT 0 CHECK (reserved_quantity >= 0),
    available_quantity numeric(18,3) GENERATED ALWAYS AS
        (on_hand_quantity - reserved_quantity) STORED,
    minimum_quantity numeric(18,3) CHECK (minimum_quantity >= 0),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, product_id),
    CHECK (reserved_quantity <= on_hand_quantity)
);

CREATE TABLE stock_reservations (
    reservation_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    order_id uuid NOT NULL,
    status varchar(15) NOT NULL CHECK (status IN ('ACTIVE','COMMITTED','RELEASED','EXPIRED')),
    requires_reconciliation boolean NOT NULL DEFAULT false,
    expires_at timestamptz NOT NULL,
    committed_at timestamptz,
    released_at timestamptz,
    release_reason text,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, reservation_id, order_id),
    UNIQUE (tenant_id, reservation_id),
    CHECK (expires_at > created_at),
    CHECK (status <> 'COMMITTED' OR committed_at IS NOT NULL),
    CHECK (status NOT IN ('RELEASED','EXPIRED') OR released_at IS NOT NULL)
);
CREATE INDEX stock_reservations_expiry_idx
    ON stock_reservations (tenant_id, status, expires_at);
-- MVP policy proposed in 5.2.12: at most one ACTIVE reservation per order.
CREATE UNIQUE INDEX stock_reservations_active_order_uq
    ON stock_reservations (tenant_id, order_id) WHERE status = 'ACTIVE';

CREATE TABLE stock_reservation_items (
    reservation_item_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    reservation_id uuid NOT NULL,
    order_id uuid NOT NULL,
    order_item_id uuid NOT NULL,
    product_id uuid NOT NULL,
    quantity numeric(18,3) NOT NULL CHECK (quantity > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, reservation_id, product_id),
    UNIQUE (tenant_id, reservation_id, order_item_id),
    UNIQUE (tenant_id, reservation_item_id),
    FOREIGN KEY (tenant_id, reservation_id, order_id)
        REFERENCES stock_reservations (tenant_id, reservation_id, order_id),
    FOREIGN KEY (tenant_id, product_id)
        REFERENCES inventory_balances (tenant_id, product_id)
);

CREATE TABLE reservation_history (
    history_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    reservation_id uuid NOT NULL,
    product_id uuid NOT NULL,
    action varchar(20) NOT NULL CHECK (action IN ('RESERVE','RELEASE','COMMIT','EXPIRE','RECONCILE')),
    quantity_delta numeric(18,3) NOT NULL,
    reserved_before numeric(18,3) NOT NULL CHECK (reserved_before >= 0),
    reserved_after numeric(18,3) NOT NULL CHECK (reserved_after >= 0),
    actor_user_id uuid,
    source_service varchar(50),
    reason text,
    occurred_at timestamptz NOT NULL,
    UNIQUE (tenant_id, history_id),
    FOREIGN KEY (tenant_id, reservation_id, product_id)
        REFERENCES stock_reservation_items (tenant_id, reservation_id, product_id),
    CHECK (reserved_after = reserved_before + quantity_delta)
);
CREATE INDEX reservation_history_product_idx
    ON reservation_history (tenant_id, product_id, occurred_at);

CREATE TABLE stock_counts (
    count_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    product_id uuid NOT NULL,
    count_session_id uuid NOT NULL,
    counted_at timestamptz NOT NULL,
    cutoff_version bigint NOT NULL CHECK (cutoff_version >= 0),
    system_quantity numeric(18,3) NOT NULL CHECK (system_quantity >= 0),
    actual_quantity numeric(18,3) NOT NULL CHECK (actual_quantity >= 0),
    delta_quantity numeric(18,3) GENERATED ALWAYS AS
        (actual_quantity - system_quantity) STORED,
    counted_by uuid NOT NULL,
    note text,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, product_id, count_session_id),
    UNIQUE (tenant_id, product_id, count_id),
    UNIQUE (tenant_id, count_id),
    FOREIGN KEY (tenant_id, product_id)
        REFERENCES inventory_balances (tenant_id, product_id)
);

CREATE TABLE stock_adjustment_requests (
    adjustment_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    product_id uuid NOT NULL,
    count_id uuid NOT NULL,
    status varchar(15) NOT NULL CHECK (status IN ('PENDING','APPROVED','REJECTED')),
    reason text NOT NULL,
    requested_by uuid NOT NULL,
    decided_by uuid,
    decided_at timestamptz,
    decision_reason text,
    supersedes_id uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, count_id),
    UNIQUE (tenant_id, adjustment_id),
    FOREIGN KEY (tenant_id, product_id, count_id)
        REFERENCES stock_counts (tenant_id, product_id, count_id),
    FOREIGN KEY (tenant_id, supersedes_id)
        REFERENCES stock_adjustment_requests (tenant_id, adjustment_id),
    CHECK (status = 'PENDING' OR (decided_by IS NOT NULL AND decided_at IS NOT NULL)),
    CHECK (status <> 'APPROVED' OR requested_by <> decided_by),
    CHECK (supersedes_id IS NULL OR supersedes_id <> adjustment_id)
);
-- MVP policy proposed in 5.2.12: avoid overlapping pending counts of a product.
CREATE UNIQUE INDEX stock_adjustment_requests_pending_product_uq
    ON stock_adjustment_requests (tenant_id, product_id) WHERE status = 'PENDING';

CREATE TABLE return_receipts (
    receipt_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    return_id uuid NOT NULL,
    order_id uuid NOT NULL,
    status varchar(15) NOT NULL CHECK (status IN ('DRAFT','CONFIRMED')),
    received_by uuid NOT NULL,
    received_at timestamptz,
    note text,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, receipt_id, order_id),
    UNIQUE (tenant_id, receipt_id),
    CHECK (status <> 'CONFIRMED' OR received_at IS NOT NULL)
);

-- The sale-transaction FK is added after stock_transactions to resolve the
-- local circular relationship; no data is inserted between these DDL steps.
CREATE TABLE return_receipt_items (
    receipt_item_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    receipt_id uuid NOT NULL,
    order_id uuid NOT NULL,
    order_item_id uuid NOT NULL,
    return_item_id uuid NOT NULL,
    product_id uuid NOT NULL,
    sale_transaction_id uuid NOT NULL,
    received_quantity numeric(18,3) NOT NULL CHECK (received_quantity > 0),
    sellable_quantity numeric(18,3) NOT NULL CHECK (sellable_quantity >= 0),
    damaged_quantity numeric(18,3) NOT NULL CHECK (damaged_quantity >= 0),
    condition_note text,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, receipt_id, return_item_id),
    UNIQUE (tenant_id, receipt_item_id),
    FOREIGN KEY (tenant_id, receipt_id, order_id)
        REFERENCES return_receipts (tenant_id, receipt_id, order_id),
    FOREIGN KEY (tenant_id, product_id)
        REFERENCES inventory_balances (tenant_id, product_id),
    CHECK (received_quantity = sellable_quantity + damaged_quantity)
);
CREATE INDEX return_receipt_items_sale_idx
    ON return_receipt_items (tenant_id, sale_transaction_id);

CREATE TABLE stock_transactions (
    transaction_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    product_id uuid NOT NULL,
    movement_type varchar(20) NOT NULL CHECK
        (movement_type IN ('STOCK_IN','STOCK_OUT','ADJUSTMENT','SALE_OUT','RETURN_IN')),
    quantity_delta numeric(18,3) NOT NULL CHECK (quantity_delta <> 0),
    on_hand_before numeric(18,3) NOT NULL CHECK (on_hand_before >= 0),
    on_hand_after numeric(18,3) NOT NULL CHECK (on_hand_after >= 0),
    reserved_before numeric(18,3) NOT NULL CHECK (reserved_before >= 0),
    reserved_after numeric(18,3) NOT NULL CHECK (reserved_after >= 0),
    order_id uuid,
    order_item_id uuid,
    reservation_id uuid,
    adjustment_id uuid,
    receipt_item_id uuid,
    operation_id uuid NOT NULL,
    actor_user_id uuid,
    source_service varchar(50),
    reason text NOT NULL,
    occurred_at timestamptz NOT NULL,
    UNIQUE (tenant_id, transaction_id, product_id, order_id, order_item_id),
    UNIQUE (tenant_id, transaction_id),
    FOREIGN KEY (tenant_id, product_id)
        REFERENCES inventory_balances (tenant_id, product_id),
    FOREIGN KEY (tenant_id, reservation_id, order_id)
        REFERENCES stock_reservations (tenant_id, reservation_id, order_id),
    FOREIGN KEY (tenant_id, adjustment_id)
        REFERENCES stock_adjustment_requests (tenant_id, adjustment_id),
    FOREIGN KEY (tenant_id, receipt_item_id)
        REFERENCES return_receipt_items (tenant_id, receipt_item_id),
    FOREIGN KEY (tenant_id, operation_id)
        REFERENCES operation_requests (tenant_id, operation_id),
    CHECK (on_hand_after = on_hand_before + quantity_delta),
    CHECK (reserved_before <= on_hand_before AND reserved_after <= on_hand_after),
    CHECK (
        (movement_type IN ('STOCK_IN','RETURN_IN') AND quantity_delta > 0)
        OR (movement_type IN ('STOCK_OUT','SALE_OUT') AND quantity_delta < 0)
        OR movement_type = 'ADJUSTMENT'
    ),
    CHECK (movement_type <> 'SALE_OUT' OR
        (order_id IS NOT NULL AND order_item_id IS NOT NULL AND reservation_id IS NOT NULL)),
    CHECK (movement_type <> 'RETURN_IN' OR receipt_item_id IS NOT NULL),
    CHECK (movement_type <> 'ADJUSTMENT' OR adjustment_id IS NOT NULL),
    CHECK (receipt_item_id IS NULL OR movement_type = 'RETURN_IN'),
    CHECK (adjustment_id IS NULL OR movement_type = 'ADJUSTMENT'),
    CHECK (reservation_id IS NULL OR movement_type = 'SALE_OUT')
);
ALTER TABLE return_receipt_items ADD CONSTRAINT return_receipt_items_sale_fk
    FOREIGN KEY (tenant_id, sale_transaction_id, product_id, order_id, order_item_id)
    REFERENCES stock_transactions (tenant_id, transaction_id, product_id, order_id, order_item_id);
CREATE UNIQUE INDEX stock_transactions_sale_out_uq
    ON stock_transactions (tenant_id, order_item_id) WHERE movement_type = 'SALE_OUT';
CREATE UNIQUE INDEX stock_transactions_return_in_uq
    ON stock_transactions (tenant_id, receipt_item_id) WHERE movement_type = 'RETURN_IN';
CREATE UNIQUE INDEX stock_transactions_adjustment_uq
    ON stock_transactions (tenant_id, adjustment_id) WHERE movement_type = 'ADJUSTMENT';
CREATE INDEX stock_transactions_history_idx
    ON stock_transactions (tenant_id, product_id, occurred_at);

COMMENT ON TABLE stock_counts IS
    'Keep finalized counts immutable, including delta=0; correct by a new count, not rewriting evidence.';
COMMENT ON TABLE stock_adjustment_requests IS
    'Service must lock count and current balance, require nonzero immutable delta and owner authorization, then add delta to CURRENT S (not actual_quantity).';
COMMENT ON TABLE stock_transactions IS
    'Immutable S ledger. Update balance, insert ledger, finish operation and write outbox in one local transaction. Cross-row and external-source checks belong to authenticated service transactions.';
COMMENT ON TABLE reservation_history IS
    'R ledger: update reserved quantity and append this history in one transaction; reservation alone does not change S.';
COMMENT ON TABLE stock_reservations IS
    'Reserve the entire order atomically. Initial expiry is 10 minutes; retries reuse identity without extending expiry. Unknown payment/stock results require reconciliation before release.';
COMMENT ON TABLE return_receipt_items IS
    'Before confirmation, lock SALE_OUT and validate its type, remaining received quantity and Sales allowance. Increase S only by sellable_quantity; damaged returns do not subtract stock again.';

