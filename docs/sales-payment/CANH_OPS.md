# Cảnh · Vận hành và tài liệu

Cảnh ơi, mình nhận thêm Payment. Bạn giúp mình chốt cấu hình chạy chung và cập nhật hướng dẫn demo khi service sẵn sàng nhé.

## Nhờ bạn xác nhận

- [ ] Kiểm tra profile payments, service nội bộ payment-service, cổng 8086 và PAYMENT_SERVICE_URL phía Order. Kiểm tra xung đột trước khi chốt. Frontend đi qua Gateway tới Order, không cần mở Payment ra Internet.
- [ ] Phối hợp cập nhật [Compose local](../../compose.local.yaml), [Compose dùng DB ngoài](../../compose.yaml) và [tài liệu biến môi trường](../environment.md). Local đã có PAYMENT_DB_PASSWORD cho bootstrap. Kiểm tra PAYMENT_DATABASE_URL, PAYMENT_DATABASE_USERNAME và PAYMENT_DATABASE_PASSWORD cho môi trường Neon theo quy ước nhóm.
- [ ] Thống nhất kiểm tra readiness, kết nối service nội bộ và cách truyền bí mật theo môi trường cùng Vĩ. Đưa tên biến và placeholder vào file mẫu, giữ giá trị thật ngoài Git.
- [ ] Chốt nơi ghi hướng dẫn khởi động, dữ liệu demo, kiểm tra lỗi và cách phân biệt cấu hình mock với dịch vụ thật. Không cần thay đổi RAG trong đợt này.

## Phần Nam bàn giao

Mình bàn giao Dockerfile, biến cần dùng, endpoint readiness, lệnh Maven và kịch bản demo. Bạn kiểm tra lại trên môi trường sạch, ghi phiên bản chạy được và phần còn thiếu.

## Cùng kiểm tra

Chạy A rồi mô phỏng Payment tạm ngừng trên môi trường thử. Order phải báo chưa xác định hoặc chưa khả dụng. Khởi động lại, thử cùng khóa và đối chiếu một giao dịch.

Xem [ca thử và hợp đồng đề xuất](HOP_DONG.md) và [kế hoạch chung](README.md). Bạn phản hồi giúp mình phần đã đồng ý, điểm cần sửa, mốc có thể thử chung và link PR hoặc tài liệu nếu có.
