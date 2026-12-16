# Thịnh · Màn hình POS và thanh toán

Thịnh ơi, mình phụ trách cả Order và Payment. Bạn giúp mình nối màn hình bán hàng vào [API qua Gateway](../SALES_POS_INTEGRATION.md) và chốt cách hiển thị khi giao dịch chưa rõ kết quả nhé.

## Nhờ bạn xác nhận

- [ ] Chốt cùng Vĩ tuyến Next.js phía server đọc cookie HttpOnly và chuyển Bearer cho Sales. Giao diện chỉ gọi Sales, không gọi Payment nội bộ.
- [ ] Nối tạo nháp, thêm dòng, chỉnh số lượng, giảm giá, xác nhận. Hiển thị số tiền Backend trả. Sau thay đổi, tải lại chi tiết và danh sách, giữ bộ lọc hiện tại.
- [ ] Khi thu ngân xác nhận đã nhận tiền, gửi `POST /api/orders/{orderId}/payments/cash` với JSON `{"cashReceived":50000}` theo số tiền thực nhận. Đơn 0 đồng gửi 0. Giữ nguyên Idempotency-Key và số tiền khi thử lại hoặc tải lại trang. Khóa nút khi đang gửi.
- [ ] Nhận 204 thì tải chi tiết và receipt. Nếu timeout hoặc 503, đọc lại đơn, dùng lại khóa cũ. Với PAID_PENDING_STOCK hiển thị “Đã thu tiền, đang chờ xuất kho”. Gặp 409 cần đối chiếu nguyên nhân trước khi tạo khóa mới.
- [ ] Nếu mất khóa sau khi đã gửi thu tiền, nút “Kiểm tra và hoàn tất đơn” gọi `POST /api/orders/{orderId}/payments/cash/recover` không body. Không tự tạo khóa mới. Khi nhận 204, hiển thị cashReceived và cashChange từ biên nhận. Nếu vẫn 503, giữ đơn để đối soát.

## Phần Nam bàn giao

Mình cung cấp đơn mẫu, phản hồi 204/409/503 và trạng thái đơn. Bạn gửi lại đường dẫn màn hình và cách chạy demo trên máy.

## Cùng kiểm tra

Chạy A, B, C. Bấm hai lần hoặc tải lại sau timeout vẫn chỉ có một giao dịch. Danh sách phản ánh trạng thái cuối, lọc đúng và mở được biên nhận.

Xem [ca thử và hợp đồng đề xuất](HOP_DONG.md) và [kế hoạch chung](README.md). Bạn phản hồi giúp mình phần đã đồng ý, điểm cần sửa, mốc có thể thử chung và link PR hoặc tài liệu nếu có.
