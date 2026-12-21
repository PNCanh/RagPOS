BEGIN;
SET LOCAL ROLE ragpos_auth_app;

-- Thu ngân đặt được giảm giá dòng và giảm giá hóa đơn trên đơn của mình.
INSERT INTO role_permissions (role_code, permission_code) VALUES ('SALES_STAFF', 'sales.discount.manage')
ON CONFLICT (role_code, permission_code) DO NOTHING;

INSERT INTO ragpos_meta.schema_migrations (version) VALUES ('004_sales_staff_discount')
ON CONFLICT (version) DO NOTHING;
COMMIT;
