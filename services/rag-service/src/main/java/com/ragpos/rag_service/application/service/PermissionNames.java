package com.ragpos.rag_service.application.service;

import java.util.Map;

/** Vietnamese descriptions of the permission codes, as authentication-service seeds them (AuthCatalogSeeder). */
final class PermissionNames {

    private PermissionNames() {
    }

    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("tenant.manage", "Quản lý danh sách, phê duyệt, khóa và gia hạn hộ kinh doanh"),
            Map.entry("policy.manage", "Cấu hình chính sách bảo mật cấp hệ thống"),
            Map.entry("audit.view.system", "Tra cứu nhật ký bảo mật toàn hệ thống"),
            Map.entry("staff.read", "Xem danh sách nhân sự trong hộ kinh doanh"),
            Map.entry("staff.create", "Tạo tài khoản quản lý và nhân viên trong hộ kinh doanh"),
            Map.entry("staff.update", "Chỉnh sửa thông tin và vai trò nhân sự trong hộ kinh doanh"),
            Map.entry("staff.lock", "Khóa, mở khóa hoặc ngừng hoạt động tài khoản nhân viên"),
            Map.entry("staff.support", "Hỗ trợ mở khóa và cấp lại mật khẩu hoặc mã PIN nhân viên"),
            Map.entry("staff.permission.manage", "Cấp hoặc thu hồi quyền bổ sung cho nhân sự"),
            Map.entry("audit.view.tenant", "Tra cứu nhật ký bảo mật trong phạm vi hộ kinh doanh"),
            Map.entry("sales.order.create", "Tạo và cập nhật đơn hàng nháp tại quầy POS"),
            Map.entry("sales.order.read.own", "Tra cứu đơn hàng do bản thân thực hiện"),
            Map.entry("sales.order.read.all", "Tra cứu toàn bộ đơn hàng của hộ kinh doanh"),
            Map.entry("sales.order.cancel", "Hủy đơn hàng chưa hoàn tất"),
            Map.entry("sales.return.create", "Tiếp nhận yêu cầu trả hàng"),
            Map.entry("sales.return.approve", "Phê duyệt yêu cầu trả hàng và hoàn tiền"),
            Map.entry("sales.discount.manage", "Thiết lập chính sách giảm giá của hộ kinh doanh"),
            Map.entry("inventory.read", "Tra cứu tồn kho, lượng giữ và danh sách sắp hết hàng"),
            Map.entry("inventory.stock_in", "Thực hiện nhập kho thủ công"),
            Map.entry("inventory.stock_out", "Thực hiện xuất kho ngoài giao dịch bán hàng"),
            Map.entry("inventory.count", "Thực hiện kiểm kê và gửi yêu cầu điều chỉnh tồn kho"),
            Map.entry("inventory.history.read", "Tra cứu lịch sử biến động và giữ hàng trong kho"),
            Map.entry("inventory.return.receive", "Tiếp nhận hàng trả vào kho"),
            Map.entry("inventory.adjust.approve", "Phê duyệt hoặc từ chối yêu cầu điều chỉnh tồn kho"),
            Map.entry("inventory.threshold.manage", "Thiết lập mức tồn kho tối thiểu"),
            Map.entry("report.view", "Xem và phân tích báo cáo doanh thu"),
            Map.entry("report.export", "Xuất tệp báo cáo doanh thu CSV"),
            Map.entry("law.access", "Tra cứu văn bản luật và hỏi đáp trợ lý pháp lý"),
            Map.entry("knowledge.manage", "Quản lý tài liệu cửa hàng cho trợ lý và hỏi đáp trên các tài liệu đó"),
            Map.entry("product.read", "Tra cứu sản phẩm"),
            Map.entry("product.manage", "Quản lý sản phẩm và danh mục"),
            Map.entry("product.export", "Xuất danh sách sản phẩm"),
            Map.entry("customer.manage", "Quản lý khách hàng")
    );

    /** "Tra cứu sản phẩm (product.read)"; an unknown code as is. */
    static String describe(String code) {
        String name = NAMES.get(code);
        return name == null ? code : name + " (" + code + ")";
    }
}
