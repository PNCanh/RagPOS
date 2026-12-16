# Lương · Database và báo cáo

Lương ơi, mình nhận thêm Payment. Mình muốn chốt cách lưu giao dịch và cách hai bên đối chiếu doanh thu trước khi nối service.

## Nhờ bạn xác nhận

- [ ] Cho mình biết cách cấp payment_db thử riêng với role ragpos_payment_app trên local và Neon. Chỉ gửi tên biến cấu hình và cách nhận thông tin qua kênh riêng.
- [ ] Cùng rà [schema hiện có](../../infra/postgres/sql/06_payment.sql). Đề xuất dùng operation_requests để lưu kết quả thu và dấu đóng theo đơn. Chốt cơ chế khóa chung cho thu và hủy khi chưa có dòng payments. Nếu cần migration, mình viết và nhờ bạn review cả [kiểm tra schema](../../infra/postgres/checks/verify.psql).
- [ ] Chốt cách nhận OrderCompleted v1 từ outbox Sales, khóa chống trùng ở inbox Report và thời điểm ghi doanh thu theo completed_at. Chỉ cộng doanh thu từ đơn hoàn tất để tránh cộng thêm lần nữa từ Payment.
- [ ] Đợt hoàn tiền, thống nhất sự kiện hoàn thành hoàn tiền theo refundId, orderId, currency, amount, refundedAt và phân bổ từng orderItemId. Chốt quy tắc làm tròn khi trả một phần.

## Phần Nam bàn giao

Mình gửi payload [OrderCompleted hiện có](../SALES_POS_INTEGRATION.md), một đơn mẫu 45.000 đ và cùng sự kiện gửi hai lần. Bạn gửi lại kết quả truy vấn báo cáo theo orderId, không cần cấp quyền đọc chéo DB.

## Cùng kiểm tra

Chạy A, H và sau đó G. Báo cáo chỉ có một đơn 45.000 đ. Sau hoàn một nửa, số thu ròng còn 22.500 đ. Đơn đang chờ xuất kho chưa cộng doanh thu.

Xem [ca thử và hợp đồng đề xuất](HOP_DONG.md) và [kế hoạch chung](README.md). Bạn phản hồi giúp mình phần đã đồng ý, điểm cần sửa, mốc có thể thử chung và link PR hoặc tài liệu nếu có.
