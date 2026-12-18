BEGIN;
SET LOCAL ROLE ragpos_auth_app;

INSERT INTO permissions (permission_code, service_name, description) VALUES
    ('product.read', 'product', 'Tra cứu sản phẩm'),
    ('product.manage', 'product', 'Quản lý sản phẩm và danh mục'),
    ('product.export', 'product', 'Xuất danh sách sản phẩm'),
    ('customer.manage', 'customer', 'Quản lý khách hàng')
ON CONFLICT (permission_code) DO NOTHING;

INSERT INTO role_permissions (role_code, permission_code)
SELECT role_code, permission_code
FROM (VALUES ('OWNER'), ('MANAGER')) AS r(role_code)
CROSS JOIN (VALUES ('product.read'), ('product.manage'), ('product.export'), ('customer.manage')) AS p(permission_code)
ON CONFLICT (role_code, permission_code) DO NOTHING;

INSERT INTO ragpos_meta.schema_migrations (version) VALUES ('003_customer_product_permissions')
ON CONFLICT (version) DO NOTHING;
COMMIT;
