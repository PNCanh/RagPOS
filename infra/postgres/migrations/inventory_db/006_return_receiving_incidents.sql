\set ON_ERROR_STOP on
BEGIN;
SET LOCAL ROLE ragpos_inventory_app;
SELECT NOT EXISTS (SELECT FROM ragpos_meta.schema_migrations WHERE version='006_return_receiving_incidents') AS apply_migration \gset
\if :apply_migration
DO $$ BEGIN
 IF NOT EXISTS (SELECT FROM ragpos_meta.schema_migrations WHERE version='005_sales_reconciliation') THEN
  RAISE EXCEPTION 'Inventory 005 required';
 END IF;
END $$;
ALTER TABLE return_receipt_items
 ADD COLUMN damage_reason_code varchar(40),
 ADD COLUMN damage_reason_detail text,
 ADD CONSTRAINT return_receipt_items_damage_reason_chk CHECK (
  (damaged_quantity=0 AND damage_reason_code IS NULL AND damage_reason_detail IS NULL)
  OR (damaged_quantity>0 AND damage_reason_code IS NOT NULL
      AND damage_reason_code IN ('PHYSICAL_DAMAGE','PACKAGING_BROKEN','EXPIRED','QUALITY_COMPROMISED','OTHER')
      AND (damage_reason_code <> 'OTHER' OR coalesce(damage_reason_detail,'') ~ '[^[:space:]]'))
 ) NOT VALID,
 ADD UNIQUE(tenant_id,receipt_id,receipt_item_id,product_id);
ALTER TABLE return_receipts ADD UNIQUE(tenant_id,receipt_id,order_id,return_id);
CREATE TABLE return_discrepancy_incidents (
 incident_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 tenant_id uuid NOT NULL, receipt_id uuid NOT NULL, receipt_item_id uuid NOT NULL,
 order_id uuid NOT NULL, return_id uuid NOT NULL, product_id uuid NOT NULL,
 discrepancy_type varchar(30) NOT NULL CHECK(discrepancy_type IN ('WRONG_QUANTITY','WRONG_CLASSIFICATION','OTHER')),
 description text NOT NULL CHECK(description ~ '[^[:space:]]' AND length(description)<=500),
 linked_count_id uuid, reported_by uuid NOT NULL, reported_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(tenant_id,incident_id), UNIQUE(tenant_id,product_id,incident_id),
 UNIQUE(tenant_id,receipt_item_id,discrepancy_type,description),
 FOREIGN KEY(tenant_id,receipt_id,order_id,return_id) REFERENCES return_receipts(tenant_id,receipt_id,order_id,return_id),
 FOREIGN KEY(tenant_id,receipt_id,receipt_item_id,product_id) REFERENCES return_receipt_items(tenant_id,receipt_id,receipt_item_id,product_id),
 CONSTRAINT incident_count_fk FOREIGN KEY(tenant_id,product_id,linked_count_id) REFERENCES stock_counts(tenant_id,product_id,count_id)
);
ALTER TABLE stock_counts ADD CONSTRAINT count_incident_fk FOREIGN KEY(tenant_id,product_id,source_incident_id)
 REFERENCES return_discrepancy_incidents(tenant_id,product_id,incident_id);
ALTER TABLE stock_count_sessions ADD CONSTRAINT session_incident_fk FOREIGN KEY(tenant_id,product_id,source_incident_id)
 REFERENCES return_discrepancy_incidents(tenant_id,product_id,incident_id);
CREATE FUNCTION reject_receipt_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Confirmed receipt history is immutable'; END $$;
CREATE TRIGGER receipt_immutable BEFORE UPDATE OR DELETE ON return_receipts
 FOR EACH ROW WHEN (OLD.status='CONFIRMED') EXECUTE FUNCTION reject_receipt_change();
CREATE TRIGGER receipt_item_immutable BEFORE UPDATE OR DELETE ON return_receipt_items
 FOR EACH ROW EXECUTE FUNCTION reject_receipt_change();
INSERT INTO ragpos_meta.schema_migrations(version) VALUES ('006_return_receiving_incidents');
\endif
COMMIT;
