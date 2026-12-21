# Vĩ · Phân quyền và xác thực

Vĩ ơi, mình cần bạn xác nhận quyền cho các thao tác thu và hoàn tiền, cùng cách các service nhận diện nhau.

## Nhờ bạn xác nhận

- [x] Hiện Order dùng GET /api/auth/me. Tạo, xác nhận và thu tiền dùng sales.order.create với người tạo đơn. Hủy dùng sales.order.cancel, giảm giá dùng sales.discount.manage. Bạn xác nhận có giữ quy tắc này hay cần quyền thu riêng.
- [x] Chốt ai được yêu cầu và duyệt hoàn với sales.return.create và sales.return.approve trong [danh mục quyền](../../infra/postgres/migrations/auth_db/002_seed_auth_catalog.sql). Xác nhận có cho cùng một người tạo và duyệt không.
- [x] Chốt cách xác thực Order gọi Payment và Payment gọi Inventory. Phân biệt xác minh phiên người dùng với xác thực service gọi nội bộ. Thống nhất với Thịnh cách chuyển cookie sang Bearer phía server.
- [x] Chuẩn bị tài khoản thử theo vai trò và hai tenant, có thể thu hồi quyền trong phiên. Không gửi mật khẩu hoặc token trong file.

## Phản hồi đã chốt từ Vĩ

1. **Quyền bán hàng/thu tiền**: Giữ nguyên `sales.order.create` (người tạo đơn) cho tạo, xác nhận và thu tiền; `sales.order.cancel` cho hủy đơn; `sales.discount.manage` cho giảm giá theo dòng (khớp `002_seed_auth_catalog.sql` và `docs/decisions.md`).
2. **Quyền trả hàng & hoàn tiền**: Chốt `sales.return.create` cho `OWNER`, `MANAGER`, `SALES_STAFF`; chốt `sales.return.approve` mặc định cho `OWNER` (có thể cấp ngoại lệ `ALLOW` cho `MANAGER` theo từng hộ kinh doanh). Với hộ kinh doanh 1 người, `OWNER` nắm cả hai quyền nên được phép tự tạo và duyệt.
3. **Tách biệt xác thực phiên người dùng & nội bộ giữa service**:
   - Phiên người dùng dùng HttpOnly cookie `ragpos_access_token` hoặc `Authorization: Bearer <jwt>`. Cả `ragpos-common` (`AuthenticationFilter` + `RemoteSessionVerifier`) và `AuthProfileClient` đều đọc trực tiếp cookie nên **FE không cần chuyển cookie sang Bearer**.
   - Giao tiếp nội bộ giữa service tách biệt rõ: `Authorization: Bearer <PAYMENT_INTERNAL_TOKEN>` cho Order → Payment (`/internal/payments/**`), `X-Internal-Token` / `X-Internal-Service-Credential` cho các luồng nội bộ khác, và `X-Internal-Secret` cho `/internal/auth/verify-session`.
4. **Tài khoản thử & kiểm thử thu hồi tức thì**: Không commit mật khẩu hay token. Toàn bộ tài khoản thử đa vai trò & 2 tenant (bao gồm kiểm thử thu hồi quyền/phiên tức thì — Ca F) được sinh tự động qua `scripts/seed-demo.mjs` và `scripts/e2e-auth-security.mjs`. Tài liệu chi tiết: [auth-api.md](../auth-api.md). Các PR đã merge: #14 (`feat/auth-rbac-tenant-admin`), #26 (`feat/web-auth-integration`), #28 (`feat/auth-hardening-and-tenant-audit`).

## Phần Nam bàn giao

Mình lấy tenantId và actorId từ phiên đã xác minh, chuyển người thao tác đến Payment để ghi nhận người thu. Mình gửi bảng kết quả theo vai trò và mã HTTP.

## Cùng kiểm tra

Chạy F và kiểm tra phiên hết hạn trả 401, thiếu quyền trả 403, không đọc được đơn tenant khác. Thu hồi quyền khi đang đăng nhập phải ngăn lần thu mới.

Xem [ca thử và hợp đồng đề xuất](HOP_DONG.md) và [kế hoạch chung](README.md). Bạn phản hồi giúp mình phần đã đồng ý, điểm cần sửa, mốc có thể thử chung và link PR hoặc tài liệu nếu có.
