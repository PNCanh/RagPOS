# Đặc tả API Xác thực, Phân quyền & Bảo mật biên Gateway

Tài liệu mô tả đầy đủ kiến trúc xác thực, quy chuẩn cookie/CORS/CSRF, cấu trúc JWT, **30 endpoint công khai** (`/api/auth/**`), **1 endpoint nội bộ** (`POST /internal/auth/verify-session`), ma trận **5 vai trò × 32 quyền mặc định**, mã lỗi chuẩn và hướng dẫn kiểm thử cục bộ của phân hệ Auth & `api-gateway`.

---

## 1. Tổng quan kiến trúc xác thực

Hệ thống hỗ trợ 2 cơ chế mang token song song:
- **HttpOnly Cookie** (`ragpos_access_token`, `ragpos_refresh_token`) — mặc định cho trình duyệt Web (`web/`).
- **Bearer JWT** (`Authorization: Bearer <accessToken>`) — tùy chọn cho CLI, Postman, Swagger UI (`bearerAuth`).

Xác minh phiên & thu hồi tức thì (`BR-FR01-06`) được thực hiện qua 2 lớp tích hợp ở các service nghiệp vụ:
- **`ragpos-common` (`AuthenticationFilter` + `RemoteSessionVerifier`)**: kiểm tra chữ ký HS256 (`JWT_SECRET` ≥ 32 byte, `JWT_ISSUER`), sau đó khi `ragpos.security.session-check=remote` (mặc định) sẽ gọi `POST {auth}/internal/auth/verify-session` kèm header `X-Internal-Secret`. Nếu `valid=false` hoặc lỗi kết nối → trả `401` (fail-closed). Nếu phiên hợp lệ nhưng user còn cờ `mustChangePassword` hoặc `mustSetupPin` → chặn `403 PASSWORD_CHANGE_REQUIRED` / `403 PIN_SETUP_REQUIRED`.
- **`AuthProfileClient` (controller cũ của `order`, `inventory`, `product`)**: gọi `GET /api/auth/me` trên mỗi request để nhận hồ sơ, quyền hiệu lực và chặn ngay phiên đã thu hồi / cờ onboarding.

Các lời gọi giữa service dùng xác thực tách biệt:
- `authentication-service` `/internal/auth/verify-session`: header `X-Internal-Secret` (`INTERNAL_AUTH_SECRET`).
- Các endpoint `/internal/**` mới (customer, report, order feed/returns/payment-result, payment qr/refunds, inventory reservations): header `X-Internal-Token` (`INTERNAL_AUTH_SECRET`).
- `product-service` / `inventory-service` `/internal/**` cũ: header `X-Internal-Service-Credential` (allowlist theo service).
- `order-service` → `payment-service` `/internal/payments/**`: `Authorization: Bearer <PAYMENT_INTERNAL_TOKEN>`.

---

## 2. Quy chuẩn Cookie, CORS, CSRF & Strip Header tại `api-gateway`

### Cookie xác thực (`AuthCookieService`)
| Tên cookie | Path | Thuộc tính | TTL mặc định |
|---|---|---|---|
| `ragpos_access_token` | `/` | `HttpOnly`, `SameSite=Lax` (`AUTH_COOKIE_SAME_SITE`), `Secure` theo `AUTH_COOKIE_SECURE` | 15 phút (`auth.access_token_ttl_minutes`) |
| `ragpos_refresh_token` | `/api/auth` | `HttpOnly`, `SameSite=Lax` (`AUTH_COOKIE_SAME_SITE`), `Secure` theo `AUTH_COOKIE_SECURE` | 7 ngày (`auth.refresh_token_ttl_days`) |

### Edge Security tại `api-gateway`
1. **Chặn truy cập `/internal/**` (`GatewayEdgeSecurityFilter`)**: mọi request ngoài đi tới `/internal` hoặc `/internal/**` (kể cả biến thể matrix parameter như `/internal;x=1/...`) đều bị từ chối `404 NOT_FOUND` trước khi route.
2. **Strip 11 header nội bộ / định danh giả mạo (`HeaderMutatingRequestWrapper`, không phân biệt hoa thường)**:
   - `X-User-Id`
   - `X-Tenant-Id`
   - `X-User-Role`
   - `X-User-Permissions`
   - `X-Session-Id`
   - `X-Gateway-Secret`
   - `X-Internal-Secret`
   - `X-Internal-Token`
   - `X-Internal-Service-Credential`
   - `X-Actor-User-Id`
   - `X-Source-Service`
3. **CORS & CSRF Origin Guard (`CsrfOriginGuardFilter`)**:
   - Chỉ áp dụng với mutating method (`POST`, `PUT`, `PATCH`, `DELETE`) dùng cookie xác thực (`ragpos_access_token` hoặc `ragpos_refresh_token`) và **không** mang header `Authorization: Bearer ...`.
   - Từ chối `403 CSRF_ORIGIN_REJECTED` nếu `Sec-Fetch-Site: cross-site`, hoặc `Origin` (nếu có) / `Referer` (nếu không có `Origin`) không khớp danh sách `CORS_ALLOWED_ORIGINS` (mặc định `http://localhost:3000`) hay chính origin của Gateway.
   - Preflight CORS cho phép `credentials: true` với các origin trong `CORS_ALLOWED_ORIGINS`.

---

## 3. Cấu trúc JWT Access Token Claims (HS256)

| Claim | Kiểu | Mô tả |
|---|---|---|
| `sub` | UUID string | ID người dùng (`userId`) |
| `sid` | UUID string | ID phiên đăng nhập (`sessionId`) |
| `tid` | UUID string \| absent/null | ID hộ kinh doanh (`tenantId`); `SYSTEM_ADMIN` không có `tenantId` |
| `role` | string | `SYSTEM_ADMIN` \| `OWNER` \| `MANAGER` \| `SALES_STAFF` \| `WAREHOUSE_STAFF` |
| `permissions` | string[] | Danh sách quyền hiệu lực tại thời điểm phát hành token |
| `uav` | number | `users.auth_version` (tăng khi khóa/mở khóa/đổi MK/đổi quyền/đổi vai trò) |
| `tav` | number \| absent/null | `tenants.auth_version` (tăng khi khóa/mở khóa tenant) |
| `iat` | epoch seconds | Thời điểm phát hành |
| `exp` | epoch seconds | Thời điểm hết hạn |
| `iss` | string | Mặc định `ragpos-auth` (`JWT_ISSUER`) |

---

## 4. Danh mục Endpoint

### 4.1. Xác thực & Hồ sơ cá nhân (`AuthController` — 11 endpoint)
| Method | Path | Xác thực / Quyền | HTTP | Request / Response chính |
|---|---|---|---|---|
| `POST` | `/api/auth/register` | Public | `201` | `{businessName, fullName, phone, email, taxCode, address, password, confirmPassword}` → `RegisterResponse` (`status: PENDING`) |
| `POST` | `/api/auth/login` | Public | `200` | `{tenantCode?, identifier, password}` → set cookies + `AuthSessionResponse` |
| `POST` | `/api/auth/refresh` | Public (refresh cookie) | `200` | Rotate cặp cookie mới → `AuthSessionResponse`; lỗi sẽ xóa cookie |
| `POST` | `/api/auth/logout` | Authenticated | `200` | Thu hồi phiên hiện tại, xóa cookie → `MessageResponse` |
| `GET` | `/api/auth/me` | Authenticated | `200` | `UserProfileResponse` (kèm `permissions`, `mustChangePassword`, `mustSetupPin`) |
| `GET` | `/api/auth/pos/staff` | Authenticated (đã qua onboarding) | `200` | `List<PosStaffResponse>` nhân sự POS trong tenant |
| `GET` | `/api/auth/invoice-header` | Authenticated, thuộc tenant (`InvoiceHeaderController`) | `200` | Query `issuedBy?` (userId người lập đơn) → `{businessName, taxCode, address, issuedByName}` của tenant người gọi; `issuedByName = null` nếu `issuedBy` không thuộc tenant. System Admin → `403 TENANT_CONTEXT_REQUIRED` |
| `POST` | `/api/auth/pin/setup` | Authenticated (không bị chặn bởi `mustSetupPin`) | `200` | `{pin, confirmPin}` → `PinSetupResponse` |
| `POST` | `/api/auth/login/pin` | Device session (tenant context) | `200` | `{tenantId, userId, pin}` → set cookies + `AuthSessionResponse` |
| `POST` | `/api/auth/password/change` | Authenticated (không bị chặn bởi `mustChangePassword`) | `200` | `{currentPassword, newPassword, confirmNewPassword}` → thu hồi toàn bộ phiên cũ, xóa cookie → `MessageResponse` |
| `POST` | `/api/auth/password/forgot` | Public | `200` | `{identifier}` → `MessageResponse` trung tính (chống dò tài khoản; chỉ `OWNER` sinh OTP) |
| `POST` | `/api/auth/password/reset` | Public | `200` | `{identifier, otp, newPassword, confirmNewPassword}` → thu hồi phiên, xóa cookie → `MessageResponse` |

### 4.2. Quản lý nhân sự, phân quyền & audit tenant (`StaffManagementController` — 8 endpoint)
| Method | Path | Quyền yêu cầu | HTTP | Request / Response chính |
|---|---|---|---|---|
| `GET` | `/api/auth/staff` | `staff.read` (cscope tenant) | `200` | Query `roleCode?`, `status?`, `search?` → `List<StaffMemberResponse>` |
| `POST` | `/api/auth/staff` | `staff.create` | `201` | `{fullName, email?, phone?, roleCode, temporaryPassword}` → `StaffMemberResponse` (`mustChangePassword: true`) |
| `PATCH` | `/api/auth/staff/{userId}` | `staff.update` + hierarchy | `200` | `{fullName?, email?, phone?, roleCode?}` → `StaffMemberResponse` |
| `POST` | `/api/auth/staff/{userId}/lock` | `staff.lock` + hierarchy | `200` | Khóa user, tăng `auth_version`, thu hồi mọi phiên ngay → `StaffMemberResponse` |
| `POST` | `/api/auth/staff/{userId}/disable` | `staff.lock` + hierarchy | `200` | Vô hiệu hóa vĩnh viễn user → `StaffMemberResponse` |
| `GET` | `/api/auth/staff/{userId}/permissions` | `staff.read` / `staff.permission.manage` | `200` | `StaffPermissionsResponse` (quyền mặc định, ngoại lệ `ALLOW`/`DENY`, quyền hiệu lực) |
| `PUT` | `/api/auth/staff/{userId}/permissions` | `staff.permission.manage` + hierarchy | `200` | `{overrides: [{permissionCode, effect}]}` → thay thế toàn bộ ngoại lệ, tăng `auth_version` → `StaffPermissionsResponse` |
| `GET` | `/api/auth/staff/audit-logs` | `audit.view.tenant` (scope tenant) | `200` | Query `actorUserId?`, `action?`, `result?`, `from?`, `to?`, `page=0`, `size=20` → `AuditLogPageResponse` (luôn ép `tenantId` của phiên hiện tại, bỏ qua mọi query `tenantId` từ client) |

### 4.3. Hỗ trợ tài khoản nhân sự (`StaffSupportController` — 3 endpoint)
| Method | Path | Quyền yêu cầu | HTTP | Request / Response chính |
|---|---|---|---|---|
| `POST` | `/api/auth/staff/{userId}/unlock` | `staff.support` + hierarchy | `200` | Mở khóa user, reset bộ đếm sai MK/PIN → `StaffSupportResponse` |
| `POST` | `/api/auth/staff/{userId}/reset-password` | `staff.support` + hierarchy | `200` | `{temporaryPassword, confirmTemporaryPassword}` → buộc đổi MK, thu hồi phiên → `StaffSupportResponse` |
| `POST` | `/api/auth/staff/{userId}/reset-pin` | `staff.support` + hierarchy | `200` | Xóa `pin_hash`, đặt lại `pin_fail_count=0` và `mustSetupPin=true` (chặn API nghiệp vụ bằng `403 PIN_SETUP_REQUIRED` tới khi cài PIN mới) → `StaffSupportResponse` |

### 4.4. Quản trị hệ thống (`SystemAdminController` — 8 endpoint)
| Method | Path | Quyền yêu cầu | HTTP | Request / Response chính |
|---|---|---|---|---|
| `GET` | `/api/auth/admin/tenants` | `tenant.manage` (`SYSTEM_ADMIN`) | `200` | Query `status?`, `search?` → `List<TenantSummaryResponse>` |
| `PATCH` | `/api/auth/admin/tenants/{tenantId}` | `tenant.manage` (`SYSTEM_ADMIN`) | `200` | `{businessName?, phone?, address?, timeZone?, currency?, serviceExpiresAt?, clearServiceExpiresAt?}` → `TenantSummaryResponse` |
| `POST` | `/api/auth/admin/tenants/{tenantId}/approve` | `tenant.manage` (`SYSTEM_ADMIN`) | `200` | `{serviceExpiresAt?}` → chuyển `PENDING` → `ACTIVE` |
| `POST` | `/api/auth/admin/tenants/{tenantId}/lock` | `tenant.manage` (`SYSTEM_ADMIN`) | `200` | Khóa tenant, tăng `tenant.auth_version`, thu hồi mọi phiên trong tenant ngay |
| `POST` | `/api/auth/admin/tenants/{tenantId}/unlock` | `tenant.manage` (`SYSTEM_ADMIN`) | `200` | `{serviceExpiresAt?}` → mở khóa tenant |
| `GET` | `/api/auth/admin/security-policies` | `policy.manage` (`SYSTEM_ADMIN`) | `200` | Trả 10 cấu hình chính sách bảo mật → `SecurityPoliciesResponse` |
| `PUT` | `/api/auth/admin/security-policies` | `policy.manage` (`SYSTEM_ADMIN`) | `200` | `{policies: {key: value}}` → cập nhật cấu hình → `SecurityPoliciesResponse` |
| `GET` | `/api/auth/admin/audit-logs` | `audit.view.system` (`SYSTEM_ADMIN`) | `200` | Query `tenantId?`, `actorUserId?`, `action?`, `result?`, `from?`, `to?`, `page=0`, `size=20` → `AuditLogPageResponse` |

### 4.5. Endpoint nội bộ (`InternalAuthController` — 2 endpoint, KHÔNG đi qua Gateway)
| Method | Path | Xác thực | HTTP | Request / Response chính |
|---|---|---|---|---|
| `POST` | `/internal/auth/verify-session` | Header `X-Internal-Secret` | `200` | `{sessionId, userId, tenantId?, userAuthVersion, tenantAuthVersion?}` → `{valid, reason?, roleCode?, permissions[], mustChangePassword, mustSetupPin}` |
| `GET` | `/internal/auth/tenants/{tenantId}/has-other-approver` | Header `X-Internal-Secret` | `200` | Query `permission`, `excludeUserId` → `{hasOtherApprover}`: còn **OWNER** ACTIVE khác (≠ `excludeUserId`) có `permission` sau override. Inventory gọi khi Chủ hộ kiểm kê lệch (XN-AUTH-05) |

---

## 5. Ma trận 5 vai trò × 32 quyền mặc định (`002` + `003`)

| Nhóm | Quyền | `SYSTEM_ADMIN` | `OWNER` | `MANAGER` | `SALES_STAFF` | `WAREHOUSE_STAFF` |
|---|---|:---:|:---:|:---:|:---:|:---:|
| Hệ thống | `tenant.manage` | ✓ | | | | |
| Hệ thống | `policy.manage` | ✓ | | | | |
| Hệ thống | `audit.view.system` | ✓ | | | | |
| Nhân sự & Audit | `staff.read` | | ✓ | ✓ | | |
| Nhân sự & Audit | `staff.create` | | ✓ | | | |
| Nhân sự & Audit | `staff.update` | | ✓ | | | |
| Nhân sự & Audit | `staff.lock` | | ✓ | | | |
| Nhân sự & Audit | `staff.support` | | ✓ | ✓ | | |
| Nhân sự & Audit | `staff.permission.manage` | | ✓ | | | |
| Nhân sự & Audit | `audit.view.tenant` | | ✓ | | | |
| Bán hàng | `sales.order.create` | | ✓ | ✓ | ✓ | |
| Bán hàng | `sales.order.read.own` | | ✓ | ✓ | ✓ | |
| Bán hàng | `sales.order.read.all` | | ✓ | | | |
| Bán hàng | `sales.order.cancel` | | ✓ | | | |
| Bán hàng | `sales.return.create` | | ✓ | ✓ | ✓ | |
| Bán hàng | `sales.return.approve` | | ✓ | | | |
| Bán hàng | `sales.discount.manage` | | ✓ | | ✓ | |
| Sản phẩm | `product.read` | | ✓ | ✓ | | |
| Sản phẩm | `product.manage` | | ✓ | ✓ | | |
| Sản phẩm | `product.export` | | ✓ | ✓ | | |
| Khách hàng | `customer.manage` | | ✓ | ✓ | | |
| Tồn kho | `inventory.read` | | ✓ | | | ✓ |
| Tồn kho | `inventory.stock_in` | | ✓ | | | ✓ |
| Tồn kho | `inventory.stock_out` | | ✓ | | | ✓ |
| Tồn kho | `inventory.count` | | ✓ | | | ✓ |
| Tồn kho | `inventory.history.read` | | ✓ | | | ✓ |
| Tồn kho | `inventory.return.receive` | | ✓ | | | ✓ |
| Tồn kho | `inventory.adjust.approve` | | ✓ | | | |
| Tồn kho | `inventory.threshold.manage` | | ✓ | | | |
| Báo cáo | `report.view` | | ✓ | | | |
| Báo cáo | `report.export` | | ✓ | | | |
| Tri thức | `law.access` | ✓ | ✓ | ✓ | ✓ | ✓ |
| **Tổng** | **32 quyền** | **4** | **29** | **10** | **4** | **7** |

### Công thức tính quyền hiệu lực
```text
effective = (role_permissions ∪ user_ALLOW_overrides) \ user_DENY_overrides
```
- Ngoại lệ **`DENY` luôn ưu tiên hơn `ALLOW`** và quyền mặc định theo vai trò.
- Mọi thay đổi `user_permissions` đều tăng `users.auth_version`, làm các phiên đang mở bị thu hồi ngay ở request kế tiếp.

### Phân cấp quản lý nhân sự (`RoleHierarchyPolicy`)
- `OWNER` quản lý được: `MANAGER`, `SALES_STAFF`, `WAREHOUSE_STAFF`.
- `MANAGER` quản lý được: `SALES_STAFF`, `WAREHOUSE_STAFF` (bị `403` khi thao tác lên `OWNER` hoặc `MANAGER` khác).
- `SALES_STAFF`, `WAREHOUSE_STAFF` không quản lý được vai trò nào.
- `SYSTEM_ADMIN` chỉ hoạt động ở scope hệ thống (không thuộc tenant nào, bị `403` trên `/api/auth/staff`, `/api/auth/staff/audit-logs`, và toàn bộ API nghiệp vụ tenant).

---

## 6. Bảng mã lỗi chuẩn

> Lưu ý: Phản hồi lỗi của `authentication-service` và `api-gateway` dùng trường **`code`** (dạng `{timestamp, status, code, message, fieldErrors}`).

| `code` | HTTP | Ý nghĩa |
|---|---|---|
| `VALIDATION_ERROR` | `400` | Dữ liệu đầu vào hoặc JSON không hợp lệ |
| `INVALID_OR_EXPIRED_OTP` | `400` | Mã OTP khôi phục sai, đã dùng hoặc hết hạn |
| `UNAUTHORIZED` | `401` | Chưa đăng nhập hoặc thiếu access token |
| `INVALID_CREDENTIALS` | `401` | Sai thông tin đăng nhập hoặc mật khẩu |
| `INVALID_PIN_CREDENTIALS` | `401` | Sai tài khoản hoặc mã PIN Quick Login |
| `INVALID_TOKEN` | `401` | Access token JWT sai chữ ký, hết hạn hoặc thiếu claims |
| `MISSING_REFRESH_TOKEN` | `401` | Thiếu refresh cookie khi gọi `/api/auth/refresh` |
| `REFRESH_TOKEN_EXPIRED` | `401` | Refresh token đã hết hạn |
| `SESSION_REVOKED` | `401` | Phiên đăng nhập đã bị thu hồi |
| `SESSION_INVALIDATED` | `401` | `auth_version` không khớp (quyền/MK/trạng thái đã thay đổi) |
| `SESSION_NOT_FOUND` | `401` | Không tìm thấy phiên đăng nhập |
| `INVALID_INTERNAL_SECRET` | `401` | Thiếu hoặc sai header `X-Internal-Secret` ở `/internal/auth/verify-session` |
| `FORBIDDEN` | `403` | Thiếu quyền hoặc vi phạm phân cấp quản lý |
| `PASSWORD_CHANGE_REQUIRED` | `403` | Tài khoản cần đổi mật khẩu tạm trước khi gọi API nghiệp vụ |
| `PIN_SETUP_REQUIRED` | `403` | Tài khoản cần thiết lập mã PIN trước khi gọi API nghiệp vụ |
| `CSRF_ORIGIN_REJECTED` | `403` | Request cookie-only bị từ chối do `Origin`/`Referer`/`Sec-Fetch-Site` không hợp lệ |
| `SELF_OPERATION_NOT_ALLOWED` | `403` | Không thể tự thay đổi quyền/khóa chính mình |
| `ACCOUNT_DISABLED` | `403` | Tài khoản đã ngừng hoạt động |
| `TENANT_PENDING` | `403` | Hộ kinh doanh đang chờ `SYSTEM_ADMIN` phê duyệt |
| `TENANT_LOCKED` | `403` | Hộ kinh doanh đang bị khóa |
| `TENANT_EXPIRED` | `403` | Gói dịch vụ của hộ kinh doanh đã hết hạn |
| `NOT_FOUND` | `404` | Đường dẫn bị chặn tại Gateway (ví dụ `/internal/**`) hoặc không tồn tại |
| `STAFF_NOT_FOUND` | `404` | Không tìm thấy nhân sự trong tenant hiện tại |
| `TENANT_NOT_FOUND` | `404` | Không tìm thấy hộ kinh doanh |
| `DUPLICATE_CONTACT` | `409` | Email hoặc số điện thoại đã tồn tại |
| `USER_DISABLED` | `409` | Không thể thao tác trên tài khoản đã vô hiệu hóa |
| `INVALID_TENANT_STATE` | `409` | Trạng thái tenant không hợp lệ cho thao tác (vd duyệt tenant không phải `PENDING`) |
| `CONFLICT` | `409` | Xung đột ràng buộc dữ liệu ở cơ sở dữ liệu |
| `INTERNAL_ERROR` | `500` | Lỗi hệ thống không mong muốn |

---

## 7. Hướng dẫn kiểm thử nhanh cục bộ

1. **Khôi phục mật khẩu `UC04` với Console OTP**:
   - Đảm bảo `authentication-service` chạy với `SPRING_PROFILES_ACTIVE=local` (mặc định trong `compose.local.yaml`) để kích hoạt `ConsoleOtpDeliveryAdapter`.
   - Gọi `POST /api/auth/password/forgot` cho tài khoản `OWNER`, đọc mã OTP 6 chữ số trong log container `authentication-service` (`[CONSOLE OTP DELIVERY] ... otp=xxxxxx`).
2. **Tạo dữ liệu demo đa vai trò**:
   ```powershell
   node scripts/seed-demo.mjs --base-url http://localhost:8080 --env-file .env.local-db
   ```
3. **Chạy bộ kiểm thử E2E bảo mật Auth xuyên suốt Gateway**:
   ```powershell
   node scripts/e2e-auth-security.mjs --base-url http://localhost:8080 --env-file .env.local-db
   ```
4. **Chạy PostgreSQL 16 Integration Test (`AuthPostgresIntegrationTest`)**:
   ```powershell
   $env:AUTH_TEST_JDBC_URL = "jdbc:postgresql://127.0.0.1:<port>/auth_db"
   $env:AUTH_TEST_DB_USER = "postgres"
   $env:AUTH_TEST_DB_PASSWORD = "<password>"
   Set-Location services\authentication-service
   .\mvnw.cmd -B verify
   ```
