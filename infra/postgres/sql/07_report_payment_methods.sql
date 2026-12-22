-- Report 002: cash / transfer split of sales and refunds (revenue cards).
-- Report cannot see Payment's tables, so facts recorded before this migration count as CASH.
-- Applied by migrations/reporting_db/002_payment_methods.sql; tests run this file directly after 07_report.sql.

ALTER TABLE report_orders
    ADD COLUMN payment_method VARCHAR(10) NOT NULL DEFAULT 'CASH'
        CHECK (payment_method IN ('CASH','TRANSFER'));

ALTER TABLE report_refunds
    ADD COLUMN refund_method VARCHAR(10) NOT NULL DEFAULT 'CASH'
        CHECK (refund_method IN ('CASH','TRANSFER'));
