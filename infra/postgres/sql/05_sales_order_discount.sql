-- Sales 002 (app-fix T04): discount on the whole order, on top of per-line discounts.
-- orders.order_discount_type/value keep what the cashier entered (AMOUNT in currency units or PERCENT of the
-- amount left after line discounts). The resulting amount is allocated to the lines in order_items.order_discount_share,
-- so line_total_amount (refunds, OrderCompleted, customer feed) is what the customer really paid for that line, and
-- orders.discount_amount stays the total discount (lines + order) behind the generated orders.total_amount.
-- Applied by migrations/sales_db/002_order_discount.sql; tests run this file directly after 05_sales.sql.

ALTER TABLE orders
    ADD COLUMN order_discount_type VARCHAR(10),
    ADD COLUMN order_discount_value NUMERIC(18,2),
    ADD CONSTRAINT orders_order_discount_pair CHECK (
        (order_discount_type IS NULL AND order_discount_value IS NULL)
        OR (order_discount_type = 'AMOUNT' AND order_discount_value >= 0)
        OR (order_discount_type = 'PERCENT' AND order_discount_value >= 0 AND order_discount_value <= 100));

ALTER TABLE order_items
    ADD COLUMN order_discount_share NUMERIC(18,2) NOT NULL DEFAULT 0 CHECK (order_discount_share >= 0),
    DROP CONSTRAINT order_items_discount_within_gross,
    DROP COLUMN line_total_amount;

ALTER TABLE order_items
    ADD COLUMN line_total_amount NUMERIC(18,2) GENERATED ALWAYS AS
        (gross_line_amount - line_discount_amount - order_discount_share) STORED,
    ADD CONSTRAINT order_items_discount_within_gross
        CHECK (line_discount_amount + order_discount_share <= gross_line_amount);
