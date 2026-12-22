-- Payment 002: bank transfer confirmed by the cashier, and how each refund was paid out.
-- TRANSFER rides the cash collection path (the cashier confirms the money arrived); it is not a provider QR.
-- Existing refunds take the method of the payment they return (QR -> TRANSFER), otherwise CASH.
-- Applied by migrations/payment_db/002_payment_methods.sql; tests run this file directly after 06_payment.sql.

ALTER TABLE payments
    DROP CONSTRAINT payments_method_check,
    ADD CONSTRAINT payments_method_check CHECK (method IN ('CASH','QR','TRANSFER'));

ALTER TABLE refunds
    ADD COLUMN refund_method VARCHAR(10) NOT NULL DEFAULT 'CASH'
        CHECK (refund_method IN ('CASH','TRANSFER'));

UPDATE refunds r SET refund_method = 'TRANSFER'
FROM payments p
WHERE p.tenant_id = r.tenant_id AND p.payment_id = r.payment_id AND p.method IN ('QR','TRANSFER');
