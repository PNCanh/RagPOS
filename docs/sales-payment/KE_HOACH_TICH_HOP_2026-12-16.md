# Kế hoạch tích hợp Order/POS và Payment · 16/12/2026

Nam phụ trách Order và Payment. Mốc đánh giá là [main 472028a](https://github.com/PNCanh/RagPOS/commit/472028a), đã gồm PR #20, #19 và #15. Đề xuất tạo nhánh tiếp theo từ main mới nhất. Chưa cần chờ toàn bộ Phase 3 để đưa hàng thật vào đơn nháp.

## Mục tiêu demo gần nhất

Thu ngân chọn sản phẩm đang bán của đúng cửa hàng, thêm 2 sản phẩm giá 25.000 đ vào đơn nháp. Người có quyền giảm 5.000 đ trên dòng. Mở lại đơn thấy 45.000 đ, hiển thị tình trạng kiểm kê và hủy nháp được. Chưa thu tiền hoặc trừ kho ở mốc này.

## PR 1 · Kết nối danh mục thật (Nam, phối hợp Cảnh và Lương)

- [ ] Chuẩn bị Product DB thử với baseline, [002](../../infra/postgres/migrations/product_db/002_product_spec_extensions.sql) và [003](../../infra/postgres/migrations/product_db/003_product_attempt_actor_id.sql). Kiểm tra phiên bản trong ragpos_meta trước khi chạy trên DB có sẵn. Thêm job Product vào CI với PRODUCT_TEST_JDBC_URL, PRODUCT_TEST_DB_USER và PRODUCT_TEST_DB_PASSWORD.
- [ ] Khai báo product-service trong Compose local và cloud, truyền PRODUCT_SERVICE_URL cho Order và cấu hình thông tin xác thực riêng cho caller order-service. Product và Payment đều mặc định 8086. Có thể giữ trong hai container riêng, cần đổi một cổng khi chạy hai JAR trên cùng máy.
- [ ] Triển khai adapter cho EditDraftOrder.ProductCatalog gọi GET /internal/products/{productId}?tenantId=… bằng X-Internal-Service-Credential. Lấy tenant từ phiên đã xác minh. Đối chiếu productId, tenantId và ACTIVE, ánh xạ productName, sku, unitCode, quantityScale, sellingPrice và currency. Giữ giá trên dòng theo snapshot. Không dùng token Payment cho Product.
- [ ] Test sản phẩm đúng, sai tenant, ngừng bán, sai đơn vị tiền, sai số lẻ, 404 và timeout. Khi lỗi, kiểm tra đơn không bị thêm dòng hoặc đổi tổng. Chạy lại [Postman 01 và 02](../order-demo/README.md) với Product thật. Cập nhật phần Catalog đã cũ trong SALES_POS_INTEGRATION.md khi bàn giao.

## PR 2 · Tra cứu POS và cảnh báo kiểm kê (Nam, Thịnh, Vĩ)

- [ ] Dùng GET /internal/products/lookup với activeOnly=true cho tên, SKU và barcode. Chốt API POS qua Order và quyền phù hợp với Vĩ. API Product công khai kiểm tra product.read nhưng seed Auth hiện không thấy quyền này. Không cấp rộng quyền quản lý sản phẩm để giải quyết việc tra cứu tại quầy.
- [ ] Tích hợp POST /internal/inventory/products/count-status theo tenantId và productIds, tối đa 500 mã mỗi lượt. Trả cho UI thời hạn kiểm kê và cảnh báo điều chỉnh âm. Phân biệt lỗi kết nối với trạng thái không kiểm kê. Kết quả tra cứu không thay thế việc giữ hàng.
- [ ] Thịnh nối màn hình Sales và Invoices đang dùng useDemo. Thống nhất đường gọi /api/orders và phiên đăng nhập với [PR #22](https://github.com/PNCanh/RagPOS/pull/22). Gateway trên mốc đánh giá đang cắt hai đoạn /api/inventory trong khi controller cần nguyên đường dẫn. Kiểm tra lại sau merge để tránh sửa trùng.
- [ ] Nghiệm thu tìm theo barcode, phân tách hai cửa hàng, hiển thị đang kiểm kê, cập nhật bộ lọc sau hủy và chạy lại demo 45.000 đ.

## Chốt song song trước PR 3 · Nam và Tuấn

Đối chiếu [các quyết định XN-ORDER và XN-PAY](../plans/00-overview-roadmap.md) với [kế hoạch Phase 3](../plans/06-phase3-sales-reservation-integration.md). Đây là đề xuất API, chưa được triển khai trên main.

| Điểm cần chốt | Phần Nam cần chuẩn bị |
| --- | --- |
| Reserve và giá P15 | StockItem hiện chỉ có productId và quantity. Bổ sung orderItemId, đơn vị, scale, giá dự kiến. Chốt việc lưu version từ Product và migration tương thích. Chỉ mở thanh toán sau VERIFIED. Trả lỗi từng dòng khi giá đổi hoặc thiếu tồn |
| Release và issue | Thống nhất khóa thử lại, người hủy, lý do và bằng chứng đóng thu. Khi xuất gửi paymentId, paidAt và danh sách dòng. Lưu đủ dữ liệu để phục hồi sau mất kết nối |
| Bảo đảm trước thu và hết hạn | Payment cần guarantee theo operationId. Phase 3 chưa chỉ rõ cơ chế chặn nhả trong lúc thu. Thống nhất service gọi, quyền, thời hạn và kết quả khi gọi lại. Một lần đọc ACTIVE không đủ ngăn hết hạn giữa kiểm tra và thu |
| Đối soát | Phân biệt từ chối một lần và đóng thu toàn đơn. Chốt ai báo late-payment-alert, xử lý mất phản hồi, kiểm tra theo orderId và cách tiếp nhận RESERVATION_EXPIRED |

## PR 3 · Giữ hàng, thu và xuất kho thật

- [ ] Chỉ nối adapter sau khi hai bên thống nhất ví dụ request/response và lỗi. Kiểm thử bằng dữ liệu mẫu chung trước, rồi chạy với các service thật.
- [ ] Nghiệm thu 45.000 đ, khách đưa 50.000 đ, thừa 5.000 đ, tồn 10 còn 8. Gửi lại sau timeout vẫn có một khoản thu, một lần xuất và một OrderCompleted. Kiểm tra đổi giá, hủy đồng thời, hết hạn, thu muộn và khôi phục khi mất khóa theo [hợp đồng](HOP_DONG.md).
- [ ] Sau khi luồng thu ổn định, cùng Lương nối outbox với Report và thử gửi trùng sự kiện. Làm trả hàng, hoàn tiền theo [Phase 4](../plans/07-phase4-return-receiving-hardening.md) sau khi thống nhất phân bổ và nhập lại kho.

## Bằng chứng và giới hạn

[CI main](https://github.com/PNCanh/RagPOS/actions/runs/49702585719) có 9 job thành công nhưng chưa bao gồm Product. Kiểm tra cục bộ trên PostgreSQL tạm với phần SQL của migration Product 002 cho 7 lỗi thiếu attempt_actor_id. Áp dụng thêm phần SQL 003 đạt 61/61. Node chạy 34/34 test *.test.mts. Chưa nghiệm thu Docker Compose, các test giao diện Vitest hoặc giao dịch thật xuyên suốt hệ thống.
