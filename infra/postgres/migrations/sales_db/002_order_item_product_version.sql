\set ON_ERROR_STOP on
BEGIN;
SET LOCAL ROLE ragpos_sales_app;

ALTER TABLE order_items ADD COLUMN IF NOT EXISTS product_version_snapshot BIGINT;

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('002_order_item_product_version')
ON CONFLICT (version) DO NOTHING;

COMMIT;
