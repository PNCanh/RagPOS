-- Migration 002 for auth_db: seed system permissions and default role_permissions mappings.
-- Run manually against an initialized auth_db (after 001_word_5_1_5_2):
--   psql -U postgres -d auth_db -v ON_ERROR_STOP=1 -f /db/migrations/auth_db/002_seed_auth_catalog.sql

\set ON_ERROR_STOP on
BEGIN;

SET LOCAL ROLE ragpos_auth_app;

SELECT NOT EXISTS (
    SELECT 1 FROM ragpos_meta.schema_migrations WHERE version = '002_seed_auth_catalog'
) AS apply_migration \gset

\if :apply_migration
INSERT INTO permissions (permission_code, service_name, description) VALUES
    ('tenant.manage', 'auth', 'Quản lý danh sách, phê duyệt, khóa và gia hạn hộ kinh doanh'),
    ('policy.manage', 'auth', 'Cấu hình chính sách bảo mật cấp hệ thống'),
    ('audit.view.system', 'auth', 'Tra cứu nhật ký bảo mật toàn hệ thống'),
    ('staff.read', 'auth', 'Xem danh sách nhân sự trong hộ kinh doanh'),
    ('staff.create', 'auth', 'Tạo tài khoản quản lý và nhân viên trong hộ kinh doanh'),
    ('staff.update', 'auth', 'Chỉnh sửa thông tin và vai trò nhân sự trong hộ kinh doanh'),
    ('staff.lock', 'auth', 'Khóa, mở khóa hoặc ngừng hoạt động tài khoản nhân viên'),
    ('staff.support', 'auth', 'Hỗ trợ mở khóa và cấp lại mật khẩu hoặc mã PIN nhân viên'),
    ('staff.permission.manage', 'auth', 'Cấp hoặc thu hồi quyền bổ sung cho nhân sự'),
    ('audit.view.tenant', 'auth', 'Tra cứu nhật ký bảo mật trong phạm vi hộ kinh doanh'),
    ('sales.order.create', 'sales', 'Tạo và cập nhật đơn hàng nháp tại quầy POS'),
    ('sales.order.read.own', 'sales', 'Tra cứu đơn hàng do bản thân thực hiện'),
    ('sales.order.read.all', 'sales', 'Tra cứu toàn bộ đơn hàng của hộ kinh doanh'),
    ('sales.order.cancel', 'sales', 'Hủy đơn hàng chưa hoàn tất'),
    ('sales.return.create', 'sales', 'Tiếp nhận yêu cầu trả hàng'),
    ('sales.return.approve', 'sales', 'Phê duyệt yêu cầu trả hàng và hoàn tiền'),
    ('sales.discount.manage', 'sales', 'Thiết lập chính sách giảm giá của hộ kinh doanh'),
    ('inventory.read', 'inventory', 'Tra cứu tồn kho, lượng giữ và danh sách sắp hết hàng'),
    ('inventory.stock_in', 'inventory', 'Thực hiện nhập kho thủ công'),
    ('inventory.stock_out', 'inventory', 'Thực hiện xuất kho ngoài giao dịch bán hàng'),
    ('inventory.count', 'inventory', 'Thực hiện kiểm kê và gửi yêu cầu điều chỉnh tồn kho'),
    ('inventory.history.read', 'inventory', 'Tra cứu lịch sử biến động và giữ hàng trong kho'),
    ('inventory.return.receive', 'inventory', 'Tiếp nhận hàng trả vào kho'),
    ('inventory.adjust.approve', 'inventory', 'Phê duyệt hoặc từ chối yêu cầu điều chỉnh tồn kho'),
    ('inventory.threshold.manage', 'inventory', 'Thiết lập mức tồn kho tối thiểu'),
    ('report.view', 'report', 'Xem và phân tích báo cáo doanh thu'),
    ('report.export', 'report', 'Xuất tệp báo cáo doanh thu CSV'),
    ('law.access', 'knowledge', 'Tra cứu văn bản luật và hỏi đáp trợ lý pháp lý')
ON CONFLICT (permission_code) DO UPDATE
SET service_name = EXCLUDED.service_name,
    description = EXCLUDED.description;

INSERT INTO role_permissions (role_code, permission_code) VALUES
    -- SYSTEM_ADMIN: quản trị nền tảng & tra cứu luật, không truy cập dữ liệu nghiệp vụ tenant
    ('SYSTEM_ADMIN', 'tenant.manage'),
    ('SYSTEM_ADMIN', 'policy.manage'),
    ('SYSTEM_ADMIN', 'audit.view.system'),
    ('SYSTEM_ADMIN', 'law.access'),

    -- OWNER: toàn quyền trong phạm vi hộ kinh doanh
    ('OWNER', 'staff.read'),
    ('OWNER', 'staff.create'),
    ('OWNER', 'staff.update'),
    ('OWNER', 'staff.lock'),
    ('OWNER', 'staff.support'),
    ('OWNER', 'staff.permission.manage'),
    ('OWNER', 'audit.view.tenant'),
    ('OWNER', 'sales.order.create'),
    ('OWNER', 'sales.order.read.own'),
    ('OWNER', 'sales.order.read.all'),
    ('OWNER', 'sales.order.cancel'),
    ('OWNER', 'sales.return.create'),
    ('OWNER', 'sales.return.approve'),
    ('OWNER', 'sales.discount.manage'),
    ('OWNER', 'inventory.read'),
    ('OWNER', 'inventory.stock_in'),
    ('OWNER', 'inventory.stock_out'),
    ('OWNER', 'inventory.count'),
    ('OWNER', 'inventory.history.read'),
    ('OWNER', 'inventory.return.receive'),
    ('OWNER', 'inventory.adjust.approve'),
    ('OWNER', 'inventory.threshold.manage'),
    ('OWNER', 'report.view'),
    ('OWNER', 'report.export'),
    ('OWNER', 'law.access'),

    -- MANAGER: quyền điều hành cơ bản; các quyền mở rộng (report, approve...) do OWNER cấp qua user_permissions
    ('MANAGER', 'staff.read'),
    ('MANAGER', 'staff.support'),
    ('MANAGER', 'sales.order.create'),
    ('MANAGER', 'sales.order.read.own'),
    ('MANAGER', 'sales.return.create'),
    ('MANAGER', 'law.access'),

    -- SALES_STAFF: bán hàng POS & tra cứu luật
    ('SALES_STAFF', 'sales.order.create'),
    ('SALES_STAFF', 'sales.order.read.own'),
    ('SALES_STAFF', 'sales.return.create'),
    ('SALES_STAFF', 'law.access'),

    -- WAREHOUSE_STAFF: vận hành kho & tra cứu luật
    ('WAREHOUSE_STAFF', 'inventory.read'),
    ('WAREHOUSE_STAFF', 'inventory.stock_in'),
    ('WAREHOUSE_STAFF', 'inventory.stock_out'),
    ('WAREHOUSE_STAFF', 'inventory.count'),
    ('WAREHOUSE_STAFF', 'inventory.history.read'),
    ('WAREHOUSE_STAFF', 'inventory.return.receive'),
    ('WAREHOUSE_STAFF', 'law.access')
ON CONFLICT (role_code, permission_code) DO NOTHING;

INSERT INTO ragpos_meta.schema_migrations (version)
VALUES ('002_seed_auth_catalog');
\else
\echo 'auth_db: 002_seed_auth_catalog already applied; skipped.'
\endif

COMMIT;
