-- Sales 003: how an order was paid and how a return is refunded, so Report can split cash from transfer.
-- Existing paid orders: QR when a QR checkout succeeded, otherwise CASH (the only other path that could pay).
-- Applied by migrations/sales_db/003_payment_methods.sql; tests run this file directly after 05_sales_order_discount.sql.

ALTER TABLE orders
    ADD COLUMN payment_method VARCHAR(10) CHECK (payment_method IN ('CASH','TRANSFER','QR'));

UPDATE orders o SET payment_method = CASE WHEN EXISTS (
        SELECT 1 FROM operation_requests r
        WHERE r.tenant_id = o.tenant_id AND r.operation_type = 'QR_CHECKOUT' AND r.status = 'SUCCEEDED'
          AND (r.request_key = CAST(o.order_id AS text) OR r.request_key LIKE CAST(o.order_id AS text) || ':%'))
    THEN 'QR' ELSE 'CASH' END
WHERE o.payment_id IS NOT NULL;

ALTER TABLE return_requests
    ADD COLUMN refund_method VARCHAR(10) NOT NULL DEFAULT 'CASH'
        CHECK (refund_method IN ('CASH','TRANSFER'));
