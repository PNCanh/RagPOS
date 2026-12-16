# Ma trận truy vết yêu cầu SRS → API → kiểm thử

Mỗi dòng nối một yêu cầu chức năng của SRS SE214 nhóm 9 với endpoint cài đặt nó, bài kiểm thử tích hợp của service (Maven, chạy trong CI job `backend`) và bước của kịch bản end-to-end `scripts/e2e-smoke.mjs` (CI job `e2e`, chạy qua Gateway trên toàn bộ compose). Số bước `[NN]` là số in ra khi chạy kịch bản.

Trạng thái: **Đủ** = có API, test service và bước e2e; **Service** = có API và test service, e2e không đi qua; **Chưa làm** = không có trong mã nguồn.

## Xác thực và quản trị (SRS 2.2.1)

| Yêu cầu | Endpoint | Test service (`authentication-service`) | E2E | Trạng thái |
| --- | --- | --- | --- | --- |
| FR01 Đăng ký hộ kinh doanh, chờ duyệt | `POST /api/auth/register` | `AuthRegisterLoginJwtIntegrationTest` | [01] | Đủ |
| FR01 Admin phê duyệt / khóa / gia hạn tenant | `GET /api/auth/admin/tenants`, `POST .../{id}/approve\|lock\|unlock\|extend` | `AuthStaffAdminIntegrationTest` | [01] | Đủ |
| FR02 Đăng nhập mật khẩu, JWT trong cookie HttpOnly, refresh, logout | `POST /api/auth/login`, `/refresh`, `/logout`, `GET /api/auth/me` | `AuthRegisterLoginJwtIntegrationTest`, `AuthFoundationIntegrationTest` | [01], [02] | Đủ |
| FR02 Chặn đăng nhập khi tenant chưa duyệt hoặc bị khóa | `POST /api/auth/login` → `403 TENANT_PENDING` / `TENANT_LOCKED` | `AuthStaffAdminIntegrationTest` | [01] | Đủ |
| FR03 Tạo nhân sự với mật khẩu tạm, bắt đổi mật khẩu lần đầu | `GET/POST /api/auth/staff`, `POST /api/auth/password/change` | `AuthStaffAdminIntegrationTest`, `AuthQuickPinAndPasswordIntegrationTest` | [02] | Đủ |
| FR03 Phân quyền theo vai trò và quyền riêng (ALLOW/DENY) | `GET /api/auth/staff/permission-catalog`, `PUT /api/auth/staff/{id}/permissions` | `AuthStaffAdminIntegrationTest`, `EffectivePermissionPersistenceAdapterTest` | [03], [05], [08], [11] (403 theo vai trò) | Đủ |
| FR03 Khóa / vô hiệu nhân sự, thu hồi phiên | `POST /api/auth/staff/{id}/lock\|disable` | `AuthStaffAdminIntegrationTest` | [15] | Đủ |
| FR04 Thiết lập PIN, đăng nhập nhanh bằng PIN trên thiết bị đã có phiên | `POST /api/auth/pin/setup`, `GET /api/auth/pos/staff`, `POST /api/auth/login/pin` | `AuthQuickPinAndPasswordIntegrationTest` | [02] | Đủ |
| FR04 Quên mật khẩu qua OTP, hỗ trợ nhân sự (mở khóa, cấp lại mật khẩu/PIN) | `POST /api/auth/password/forgot\|reset`, `POST /api/auth/staff/{id}/unlock\|reset-password\|reset-pin` | `AuthRecoveryAndStaffSupportIntegrationTest` | — | Service |
| Chính sách bảo mật (độ dài mật khẩu, số lần sai, TTL token) | `GET/PUT /api/auth/admin/policies` | `AuthStaffAdminIntegrationTest`, `PasswordPolicyValidatorTest` | — | Service |
| Nhật ký audit | `GET /api/auth/audit` | `AuthStaffAdminIntegrationTest` | — | Service |
| Hồ sơ tenant cho service khác | `GET /api/auth/internal/tenants/{id}` | `InternalTenantEndpointIntegrationTest` | gián tiếp qua [08] (múi giờ báo cáo) | Đủ |

## Danh mục sản phẩm và khách hàng (SRS 2.2.2, 2.2.3)

| Yêu cầu | Endpoint | Test service | E2E | Trạng thái |
| --- | --- | --- | --- | --- |
| Danh mục hàng hóa | `GET/POST/PUT /api/categories` | `ProductApiIntegrationTest` | [03] | Đủ |
| Sản phẩm: SKU/barcode duy nhất theo tenant, đơn vị, `quantityScale`, giá bán | `GET/POST/PUT /api/products`, `GET /api/products/{id}` | `ProductApiIntegrationTest`, `ProductDatabaseTest` | [03] | Đủ |
| Tìm sản phẩm theo tên / SKU / barcode | `GET /api/products?q=` | `ProductApiIntegrationTest` | [03] | Đủ |
| Tạo sản phẩm khởi tạo tồn kho 0 | Product → Inventory `POST /internal/balances` | `ProductApiIntegrationTest`, `InventoryBalanceApiIntegrationTest` | [03] | Đủ |
| Tra cứu sản phẩm theo lô cho Sales/Inventory | `GET /internal/products/batch?ids=` | `ProductApiIntegrationTest` | [06] (snapshot dòng đơn) | Đủ |
| Hồ sơ khách hàng: tạo, sửa, ngừng giao dịch; số điện thoại duy nhất theo tenant | `GET/POST/PUT /api/customers`, `GET /api/customers/{id}` → `409 PHONE_EXISTS`, `400 INVALID_PHONE` | `CustomerApiIntegrationTest` (`customer-service`) | [04] | Đủ |
| Tìm khách theo tên / số điện thoại / email, tra đúng số | `GET /api/customers?q=`, `GET /api/customers?phone=` | `CustomerApiIntegrationTest` | [04] | Đủ |
| Chọn khách khi bán (FR-POS05), khách vãng lai không cần hồ sơ | Sales `PUT /api/orders/{id}/customer {customerId}` → Customer `GET /internal/customers/{id}` (`400 CUSTOMER_NOT_FOUND` khi không có / khác tenant) | `OrderDraftApiIntegrationTest`, `CustomerApiIntegrationTest` | [05], [13] | Đủ |

## Kho (SRS 2.2.4, FR-INV)

| Yêu cầu | Endpoint | Test service (`inventory-service`) | E2E | Trạng thái |
| --- | --- | --- | --- | --- |
| FR-INV01 Tồn kho: `S`, `R`, `A = S − R` | `GET /api/inventory/balances`, `/{productId}` | `InventoryBalanceApiIntegrationTest`, `InventoryDatabaseTest` | [03]–[12] | Đủ |
| FR-INV02 Nhập kho, idempotent theo `Idempotency-Key` | `POST /api/inventory/stock-in` | `StockMovementApiIntegrationTest` | [05] | Đủ |
| FR-INV03 Xuất kho có lý do, không vượt khả dụng | `POST /api/inventory/stock-out` → `409 INSUFFICIENT_STOCK` | `StockMovementApiIntegrationTest` | [05] | Đủ |
| FR-INV04 Kiểm kê: ghi số thực đếm, `cutoff_version`, chênh lệch so với `S`; không đổi tồn | `POST /api/inventory/counts`, `GET /api/inventory/counts?productId=` | `InventoryCountAdjustApiIntegrationTest` | [10] | Đủ |
| FR-INV05 Điều chỉnh tồn có duyệt: một yêu cầu `PENDING`/sản phẩm, người duyệt khác người yêu cầu, cộng chênh lệch vào `S` hiện tại, idempotent | `POST /api/inventory/adjustments`, `GET .../adjustments?status=`, `POST .../adjustments/{id}/approve|reject` → `409 SELF_APPROVAL_FORBIDDEN`, `409 ADJUSTMENT_BELOW_RESERVED` | `InventoryCountAdjustApiIntegrationTest` | [10], [12] | Đủ |
| FR-INV06 Ngưỡng tồn tối thiểu, cảnh báo sắp hết | `PUT /api/inventory/balances/{id}/minimum`, `GET /api/inventory/balances?lowStock=true` | `InventoryBalanceApiIntegrationTest` | [05] | Đủ |
| FR-INV07 Lịch sử biến động | `GET /api/inventory/transactions`, `/reservations/history` | `InventoryBalanceApiIntegrationTest`, `StockMovementApiIntegrationTest` | [05] | Đủ |
| FR-INV08 Giữ hàng khi xác nhận đơn, giải phóng, hết hạn 10 phút | `POST /internal/reservations`, `.../release`, scheduler hết hạn | `ReservationApiIntegrationTest` | [06], [11] | Đủ |
| FR-INV09 Trừ kho khi thanh toán xong (commit) | `POST /internal/reservations/{id}/commit` | `ReservationApiIntegrationTest` | [07] | Đủ |
| FR-INV10 Nhận hàng trả về kho | `POST /api/inventory/return-receipts`, `.../{id}/confirm` | `ReturnReceiptApiIntegrationTest` | [09] | Đủ |

## Bán hàng (SRS 2.2.4, FR-POS)

| Yêu cầu | Endpoint | Test service (`order-service`, `payment-service`) | E2E | Trạng thái |
| --- | --- | --- | --- | --- |
| FR-POS01 Tạo đơn nháp, số đơn `HD-yyyyMMdd-NNNN` | `POST /api/orders` | `OrderDraftApiIntegrationTest`, `OrderDatabaseTest` | [06] | Đủ |
| FR-POS02–03 Thêm / sửa / xóa dòng, chặn sản phẩm ngừng bán | `POST/PUT/DELETE /api/orders/{id}/items` | `OrderDraftApiIntegrationTest` | [06] | Đủ |
| FR-POS04 Tổng tiền tính ở server, số lượng theo `quantityScale` | trả về trong `OrderView` | `OrderDraftApiIntegrationTest` | [06] (gạo 1,5 kg) | Đủ |
| FR-POS05 Giảm giá % hoặc số tiền, trong chính sách của Chủ hộ | `PUT /api/orders/{id}/discount`, `GET/PUT /api/discounts/policy` | `OrderDraftApiIntegrationTest` | [06] | Đủ |
| FR-POS06 Xác nhận đơn, đối chiếu tổng, giữ hàng | `POST /api/orders/{id}/confirm` → `AWAITING_PAYMENT` | `OrderLifecycleApiIntegrationTest` | [06] | Đủ |
| FR-POS07 Thanh toán tiền mặt (tiền khách đưa ≥ phải thu) | `POST /api/orders/{id}/payments {method: CASH}` | `OrderCheckoutApiIntegrationTest`, `PaymentApiIntegrationTest` | [11] | Đủ |
| FR-POS07 Thanh toán QR, webhook có chữ ký, giả lập khách đã trả | `POST /api/orders/{id}/payments {method: QR}`, `GET .../payment-status`, `POST /api/payments/{id}/mock/confirm`, `POST /api/payments/webhooks/{provider}` | `PaymentApiIntegrationTest`, `SalesNotificationIntegrationTest` | [07] | Đủ |
| FR-POS08 Hoàn tất đơn: trừ kho, phát sự kiện `OrderCompleted` | `POST /internal/orders/{id}/payment-result` → `COMPLETED` | `OrderCheckoutApiIntegrationTest` | [07] | Đủ |
| FR-POS09 Lịch sử đơn theo quyền (`read.own` / `read.all`), chi tiết có nhật ký | `GET /api/orders`, `/{id}`, `/{id}/detail` | `OrderHistoryApiIntegrationTest` | [13] | Đủ |
| FR-POS10 Hủy đơn theo quyền, giải phóng giữ hàng, chặn đơn đã thu tiền | `POST /api/orders/{id}/cancel` → `CANCELLED` / `409 ORDER_PAID` | `OrderHistoryApiIntegrationTest` | [11] | Đủ |
| FR-POS11 Trả hàng một phần, duyệt bởi người có quyền, hoàn tiền | `POST /api/returns`, `.../{id}/approve\|reject`, `GET /api/returns/{id}`, Payment `POST /internal/payments/{id}/refunds` | `ReturnApiIntegrationTest`, `PaymentApiIntegrationTest` | [09] | Đủ |

## Báo cáo (SRS 2.2.4, FR-REP)

| Yêu cầu | Endpoint | Test service (`report-service`) | E2E | Trạng thái |
| --- | --- | --- | --- | --- |
| FR-REP01 Nhận sự kiện đơn hoàn tất, không trùng | `POST /internal/events` (inbox) | `ReportIngestIntegrationTest` | [08] | Đủ |
| FR-REP02 Hoàn tiền tính vào ngày hoàn | `POST /internal/events` (`RefundSucceeded`) | `ReportIngestIntegrationTest` | [09] | Đủ |
| FR-REP03 Doanh thu theo ngày / tuần / tháng | `GET /api/reports/revenue?groupBy=` | `ReportQueryApiIntegrationTest` | [08], [09] | Đủ |
| FR-REP04 Doanh thu theo sản phẩm | `GET /api/reports/products` | `ReportQueryApiIntegrationTest` | — | Service |
| FR-REP05 Xuất CSV từ snapshot | `POST /api/reports/snapshots`, `POST /api/reports/exports`, `GET .../exports/{id}/file` | `ReportQueryApiIntegrationTest` | — | Service |
| FR-REP06 Đối chiếu định kỳ với Sales / Payment | scheduler 5 phút, `GET /internal/orders/completed`, `GET /internal/refunds/succeeded` | `ReportIngestIntegrationTest` | — | Service |

## Trợ lý pháp luật (SRS 2.2.5)

| Yêu cầu | Endpoint | Test service (`rag-service`) | E2E | Trạng thái |
| --- | --- | --- | --- | --- |
| FR-KG01 Kho văn bản luật: cây Chương/Điều/Khoản, quan hệ, hiệu lực | `GET /api/law/documents`, `/{id}`, `GET /api/law/nodes/{id}` | `LawApiIntegrationTest`, `LawDatabaseTest`, `SeedFilesValidationTest` | [14] (qua trích dẫn) | Đủ |
| FR-KG01 Tra cứu lai (toàn văn bỏ dấu + vector) | `GET /api/law/search?q=` | `LawApiIntegrationTest` | [14] | Đủ |
| FR-KG02 Hỏi đáp có trích dẫn, từ chối ngoài phạm vi | `POST /api/law/conversations/{id}/messages` → `ANSWERED` / `NO_EVIDENCE` / `OUT_OF_SCOPE` | `LawAssistantIntegrationTest` | [14] | Đủ |
| FR-KG03 Lịch sử hội thoại theo người dùng | `GET/POST /api/law/conversations`, `GET .../{id}` | `LawAssistantIntegrationTest` | [14] | Đủ |
| Nạp lại kho văn bản | `POST /api/law/admin/reingest` (SYSTEM_ADMIN) | `LawApiIntegrationTest` | — | Service |

## Phi chức năng và hạ tầng

| Yêu cầu | Cách kiểm | Trạng thái |
| --- | --- | --- |
| Chạy local một lệnh (SRS 2.3, 6.5) | `scripts/start-local.*`; CI job `e2e` dựng toàn bộ compose từ `.env.example` | Đủ |
| Schema 8 database đúng chương 5 | `infra/postgres/checks/verify.psql`, `smoke.psql` (CI job `database`) | Đủ |
| Cách ly tenant trong JWT và dữ liệu | `JwtVerifierTest` (`ragpos-common`), mọi `*ApiIntegrationTest` dùng token tenant khác | Service |
| Idempotency mọi thao tác ghi tiền / kho | `operation_requests` + `Idempotency-Key`; `StockMovementApiIntegrationTest`, `PaymentApiIntegrationTest` | Đủ ([05]) |
| Dữ liệu demo | `scripts/seed-demo.mjs` (idempotent) | Đủ |
