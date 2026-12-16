# Vĩ · Phân quyền và xác thực

Vĩ ơi, mình cần bạn xác nhận quyền cho các thao tác thu và hoàn tiền, cùng cách các service nhận diện nhau.

## Nhờ bạn xác nhận

- [ ] Hiện Order dùng GET /api/auth/me. Tạo, xác nhận và thu tiền dùng sales.order.create với người tạo đơn. Hủy dùng sales.order.cancel, giảm giá dùng sales.discount.manage. Bạn xác nhận có giữ quy tắc này hay cần quyền thu riêng.
- [ ] Chốt ai được yêu cầu và duyệt hoàn với sales.return.create và sales.return.approve trong [danh mục quyền](../../infra/postgres/migrations/auth_db/002_seed_auth_catalog.sql). Xác nhận có cho cùng một người tạo và duyệt không.
- [ ] Chốt cách xác thực Order gọi Payment và Payment gọi Inventory. Phân biệt xác minh phiên người dùng với xác thực service gọi nội bộ. Thống nhất với Thịnh cách chuyển cookie sang Bearer phía server.
- [ ] Chuẩn bị tài khoản thử theo vai trò và hai tenant, có thể thu hồi quyền trong phiên. Không gửi mật khẩu hoặc token trong file.

## Phần Nam bàn giao

Mình lấy tenantId và actorId từ phiên đã xác minh, chuyển người thao tác đến Payment để ghi nhận người thu. Mình gửi bảng kết quả theo vai trò và mã HTTP.

## Cùng kiểm tra

Chạy F và kiểm tra phiên hết hạn trả 401, thiếu quyền trả 403, không đọc được đơn tenant khác. Thu hồi quyền khi đang đăng nhập phải ngăn lần thu mới.

Xem [ca thử và hợp đồng đề xuất](HOP_DONG.md) và [kế hoạch chung](README.md). Bạn phản hồi giúp mình phần đã đồng ý, điểm cần sửa, mốc có thể thử chung và link PR hoặc tài liệu nếu có.
