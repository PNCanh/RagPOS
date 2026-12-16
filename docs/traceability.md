# Ma trận truy vết yêu cầu → API → kiểm thử

Mô tả code thực tế trên nhánh này. Mỗi dòng nối một yêu cầu với controller, bài kiểm thử trong `services/*/src/test` và bước của `scripts/e2e_flow.py` (chạy bằng `bash scripts/e2e.sh`, qua Gateway, stack Compose cô lập; số bước `[n.m]` là số in ra khi chạy). `scripts/e2e_flow.py` không phủ rag-service, web, kiểm kê, PIN/khôi phục.

Đánh số yêu cầu: `FR-PROD01–08`, `FR-INV01–10` theo `docs/requirements/product-inventory-spec.md`; `FR-POS01–11` theo bảng truy vết trong `BAO_CAO_KIEM_THU.md` của nhánh này (FR-POS02 Tìm sản phẩm, FR-POS04 Tính tiền và giảm giá, FR-POS05 Gắn khách hàng); `FR-REP01–06`, `FR-KG01–03` và `FR01–04` (Auth) theo SRS SE214 nhóm 9.

Trạng thái: **Đủ** = có API, test service và bước e2e; **Service** = có API và test service, e2e không đi qua; **Chưa làm** = không có trong mã nguồn. Test tích hợp PostgreSQL chỉ chạy khi đặt biến `*_TEST_JDBC_URL` (xem README); thiếu biến thì bị bỏ qua.

## Xác thực và quản trị (SRS 2.2.1, `authentication-service`)

| Yêu cầu | Controller / endpoint | Test | E2E | Trạng thái |
| --- | --- | --- | --- | --- |
| FR01 Đăng ký hộ kinh doanh, Admin duyệt / khóa / mở khóa | `AuthController` `POST /api/auth/register`; `SystemAdminController` `GET /api/auth/admin/tenants`, `PATCH .../{id}`, `POST .../{id}/approve\|lock\|unlock` | `AuthRegisterLoginJwtIntegrationTest`, `AuthSystemAdminIntegrationTest` | [1.2], [1.3] (cần `BOOTSTRAP_ADMIN_PASSWORD`, xem decisions.md) | Đủ |
| FR02 Đăng nhập, JWT cookie, refresh, logout, `me` | `AuthController` `/login`, `/refresh`, `/logout`, `/me` | `AuthRegisterLoginJwtIntegrationTest`, `AuthFoundationIntegrationTest`, `AuthInternalSessionVerifyIntegrationTest` | [1.1], [1.4] | Đủ |
| FR03 Nhân sự, mật khẩu tạm, phân quyền theo vai trò và quyền riêng | `StaffManagementController` `/api/auth/staff[/{id}]`, `.../lock\|disable`, `GET/PUT .../{id}/permissions`; `POST /api/auth/password/change` | `AuthStaffManagementAndPermissionsIntegrationTest`, `EffectivePermissionPersistenceAdapterTest`, `RoleHierarchyPolicyTest`, `PasswordPolicyValidatorTest` | — (e2e chỉ dùng OWNER) | Service |
| FR04 PIN, đăng nhập nhanh | `POST /api/auth/pin/setup`, `GET /api/auth/pos/staff`, `POST /api/auth/login/pin` | `AuthQuickPinAndPasswordIntegrationTest` | — | Service |
| FR04 Quên mật khẩu, hỗ trợ nhân sự | `POST /api/auth/password/forgot\|reset`; `StaffSupportController` `.../unlock\|reset-password\|reset-pin` | `AuthRecoveryAndStaffSupportIntegrationTest` | — | Service |
| Chính sách bảo mật, nhật ký audit | `GET/PUT /api/auth/admin/security-policies`, `GET /api/auth/admin/audit-logs` | `AuthSystemAdminIntegrationTest`, `SecurityPolicyValidatorTest` | — | Service |
| Xác minh phiên cho service khác | `InternalAuthController` `POST /internal/auth/verify-session` | `AuthInternalSessionVerifyIntegrationTest`, `RemoteSessionVerifierTest` (`ragpos-common`) | gián tiếp ([0.2], mọi bước dùng JWT) | Đủ |

## Danh mục sản phẩm và khách hàng (SRS 2.2.2, 2.2.3)

| Yêu cầu | Controller / endpoint | Test | E2E | Trạng thái |
| --- | --- | --- | --- | --- |
| FR-PROD05 Danh mục | `CategoryController` `/api/categories` | `CategoryControllerTest`, `ProductPostgresIntegrationTest` | [2.1] | Đủ |
| FR-PROD01–04 Tạo, SKU/barcode, đơn vị và giá, sửa/ngừng bán | `ProductController` `POST/PUT /api/products`, `.../discontinue\|reactivate` | `CreateProductTest`, `UpdateProductTest`, `ProductValidatorTest`, `ProductControllerTest`, `ProductPostgresIntegrationTest` | [2.2], [2.3] | Đủ |
| FR-PROD06 Tồn ban đầu (gọi inventory), retry | `POST /api/products/{id}/initial-stock/retry`; inventory `InternalInventoryController` `/internal/inventory/initial-stock` | `RetryInitialStockTest`, `HttpInventoryProvisionClientTest`, `InitializeProductBalanceTest` | [2.4] | Đủ |
| FR-PROD07 Tìm và xem | `GET /api/products`, `GET /api/products/{id}`; nội bộ `InternalProductController` | `ProductControllerTest`, `InternalProductControllerTest` | gián tiếp [3.1] (order đọc `/internal/products/{id}`) | Đủ |
| FR-PROD08 Xuất danh sách | `GET /api/products/export` | `ProductControllerTest` | — | Service |
| Hồ sơ khách hàng: tạo, sửa, ngừng; SĐT duy nhất theo tenant, cách ly tenant | `CustomerController` `/api/customers`; `InternalCustomerController` | `CustomerApiIntegrationTest`, `CustomerDatabaseTest` | [2.6] | Đủ |
| Tìm khách theo tên / SĐT / email | `GET /api/customers?q=&phone=` | `CustomerApiIntegrationTest` | — | Service |

## Kho (SRS 2.2.4, `inventory-service`)

| Yêu cầu | Controller / endpoint | Test | E2E | Trạng thái |
| --- | --- | --- | --- | --- |
| FR-INV01 Tra tồn `S`, `R`, `A` | `InventoryBalanceController` `GET /api/inventory/balances[/{id}]`, `/scan` | `InventoryCoreControllersTest`, `InventoryCorePostgresIntegrationTest`, `HttpProductCatalogClientTest` | [2.4], [3.2] | Đủ |
| FR-INV02 Nhập kho, idempotent | `StockVoucherController` `POST /api/inventory/vouchers/stock-in`, `.../transactions/{id}/compensate` | `CreateStockInVoucherTest`, `CompensateStockTransactionTest` | [2.5] | Đủ |
| FR-INV03 Xuất kho ngoài bán | `POST /api/inventory/vouchers/stock-out` | `CreateStockOutVoucherTest` | — | Service |
| FR-INV04 Kiểm kê theo phiên | `StockCountController` `/api/inventory/counts/sessions[...]` | `StockCountPolicyTest`, `OpenAndManageCountSessionTest`, `SubmitCountResultTest`, `StockCountControllersTest`, `StockCountPostgresIntegrationTest` | — | Service |
| FR-INV05 Xử lý chênh lệch: duyệt/từ chối/rút | `StockAdjustmentController` `/api/inventory/adjustments[...]` | `ProcessAdjustmentRequestTest`, `StockCountPostgresIntegrationTest` | — | Service |
| FR-INV06 Ngưỡng tồn tối thiểu, cảnh báo | `PUT /api/inventory/balances/{id}/threshold`; `InventoryAlertController` `/api/inventory/alerts` | `ManageThresholdTest`, `InventoryRulesTest` | — | Service |
| FR-INV07 Lịch sử biến động | `StockLedgerController` `/api/inventory/ledger/stock[...]`, `/operations/{type}/{key}` | `InventoryCoreControllersTest`, `DispatchOutboxEventsTest` | — | Service |
| FR-INV08 Giữ / giải phóng / hết hạn hold | `InternalReservationController` `POST /internal/inventory/reservations`, `.../{id}/release\|guarantee` | `ManageReservationsTest`, `InternalReservationAuthWebTest`, `ReservationPostgresIntegrationTest`, `SalesHttpClientTest` (order: `InventoryHttpClientTests`) | [3.1], [4.6] (hết hạn bằng scheduler chưa có bước) | Đủ |
| FR-INV09 Xuất bán khi thanh toán xong | `.../reservations/{id}/commit` | `ReservationPostgresIntegrationTest` | [3.2], [4.5] | Đủ |
| FR-INV10 Nhận hàng trả về kho | `ReturnReceiptController` `POST/GET /api/inventory/return-receipts` | `ReturnReceiptPostgresIntegrationTest`, `ReturnReceiptAuthWebTest`, `ReturnSalesClientTest` | [5.7], [5.9], [5.10], [5.11] | Đủ |

## Bán hàng (SRS 2.2.4, `order-service`, `payment-service`)

| Yêu cầu | Controller / endpoint | Test | E2E | Trạng thái |
| --- | --- | --- | --- | --- |
| FR-POS01 Tạo đơn nháp, idempotent | `OrderController` `POST /api/orders` | `DraftOrderIntegrationTests`, `OrderControllerTests` | [3.1] | Đủ |
| FR-POS02 Tìm sản phẩm | Dùng `GET /api/products?q=` của product-service; order không có API tìm riêng | `ProductControllerTest` | [2.2] (chỉ tạo) | Service |
| FR-POS03 Chi tiết đơn: thêm/sửa/xóa dòng, chặn sản phẩm không ACTIVE | `OrderItemsController` `POST/PATCH/DELETE /api/orders/{id}/items[/{productId}]` | `DraftOrderIntegrationTests`, `OrderLineTests`, `ProductAndCustomerHttpClientTests` | [3.1] | Đủ |
| FR-POS04 Tính tiền ở server, giảm giá cố định theo dòng | `PUT /api/orders/{id}/items/{productId}/discount` (`sales.discount.manage`) | `DraftOrderIntegrationTests`, `OrderLineTests` | — | Service |
| FR-POS05 Gắn khách hàng | `OrderCustomerController` `PUT/GET /api/orders/{id}/customer` → customer `GET /internal/customers/{id}` | `OrderLoopIntegrationTests`, `NewPathsAuthWebTests`, `ProductAndCustomerHttpClientTests` | [3.1] | Đủ |
| FR-POS06 Xác nhận đơn, giữ hàng | `OrderLifecycleController` `POST /api/orders/{id}/confirm` → inventory reserve | `DraftOrderIntegrationTests`, `OrderLoopIntegrationTests`, `InventoryHttpClientTests` | [3.1] | Đủ |
| FR-POS07 Thanh toán tiền mặt | `POST /api/orders/{id}/payments/cash` (+`/recover`) → payment `InternalPaymentController` | `DraftOrderIntegrationTests`, `PaymentHttpClientTests` (order); `CashPaymentIntegrationTests`, `InternalPaymentControllerTests` (payment) | [3.2], [3.3] | Đủ |
| FR-POS07 Thanh toán QR, webhook ký HMAC, mock | `QrCheckoutController`; payment `QrPaymentController`, `InternalQrPaymentController` | `QrCheckoutIntegrationTests`, `QrCheckoutWebTests` (order); `QrPaymentsTests`, `QrPaymentWebTests`, `QrPaymentIntegrationTests` (payment) | [4.1]–[4.5], [4.7] (webhook ký đúng và dedupe chưa có bước) | Đủ |
| FR-POS08 Hoàn tất đơn, biên nhận, sự kiện `OrderCompleted` | `GET /api/orders/{id}/receipt`; `PaymentResultController` | `DraftOrderIntegrationTests` (`demonstratesCashSaleThroughHttpApiWithSafeStockRetry`), `QrCheckoutIntegrationTests` | [3.2], [3.3], [4.5], [6.1] | Đủ |
| FR-POS09 Tra cứu đơn theo quyền | `GET /api/orders`, `/{id}`, `/{id}/history` | `DraftOrderIntegrationTests`, `OrderControllerTests` | — | Service |
| FR-POS10 Hủy đơn, giải phóng hold | `POST /api/orders/{id}/cancel` | `DraftOrderIntegrationTests`, `QrCheckoutIntegrationTests` | [4.6] | Đủ |
| FR-POS11 Trả hàng một phần, duyệt, hoàn tiền | `ReturnController` `/api/returns[...]`; `InternalReturnController`; payment `InternalRefundController` | `ReturnsIntegrationTests`, `ReturnAuthWebTests` (order); `RefundsTests`, `RefundWebTests`, `RefundIntegrationTests` (payment) | [5.1]–[5.11] | Đủ |

Không có: chính sách giảm giá của tenant (`/api/discounts`), giảm theo %, giảm toàn đơn.

## Báo cáo (SRS 2.2.4, `report-service`)

| Yêu cầu | Controller / endpoint | Test | E2E | Trạng thái |
| --- | --- | --- | --- | --- |
| FR-REP01 Nhận `OrderCompleted`, không trùng | `InternalEventController` `POST /internal/events` | `ReportIngestIntegrationTest`, `ReportDatabaseTest` | [6.1] (qua outbox) | Đủ |
| FR-REP02 Hoàn tiền tính vào ngày hoàn | `POST /internal/events` (`RefundSucceeded`) | `ReportIngestIntegrationTest` | [6.1] | Đủ |
| FR-REP03 Doanh thu theo ngày/tuần/tháng | `ReportController` `GET /api/reports/revenue` | `ReportQueryApiIntegrationTest` | [6.1], [6.5] | Đủ |
| FR-REP04 Doanh thu theo sản phẩm | `GET /api/reports/products` | `ReportQueryApiIntegrationTest` | [6.2] | Đủ |
| FR-REP05 Snapshot và xuất CSV | `POST/GET /api/reports/snapshots`, `/exports[...]` | `ReportQueryApiIntegrationTest` | [6.3], [6.4] | Đủ |
| FR-REP06 Đối soát định kỳ với order/payment | `ReconciliationService` (5 phút) ← `GET /internal/orders/completed`, `/internal/refunds/succeeded` | `ReportIngestIntegrationTest` | — (feed thật chưa có bước) | Service |

## Trợ lý pháp luật (SRS 2.2.5, `rag-service`)

| Yêu cầu | Endpoint | Test | E2E | Trạng thái |
| --- | --- | --- | --- | --- |
| FR-KG01 Kho văn bản luật: cây Chương/Điều/Khoản, quan hệ, hiệu lực | `LawController` `GET /api/law/documents`, `/{id}`, `GET /api/law/nodes/{id}` | `LawApiIntegrationTest`, `LawDatabaseTest`, `SeedFilesValidationTest` | — | Service |
| FR-KG01 Tra cứu lai (toàn văn bỏ dấu + vector) | `GET /api/law/search?q=` | `LawApiIntegrationTest` | — | Service |
| FR-KG02 Hỏi đáp có trích dẫn, từ chối ngoài phạm vi | `LawAssistantController` `POST /api/law/conversations/{id}/messages` | `LawAssistantIntegrationTest` | — | Service |
| FR-KG03 Lịch sử hội thoại theo người dùng | `GET/POST /api/law/conversations`, `GET .../{id}` | `LawAssistantIntegrationTest` | — | Service |
| Nạp lại kho văn bản | `POST /api/law/admin/reingest` (SYSTEM_ADMIN) | `LawApiIntegrationTest` | — | Service |

## Phi chức năng và hạ tầng

| Yêu cầu | Cách kiểm | Trạng thái |
| --- | --- | --- |
| Chạy local một lệnh | `scripts/start-local.*` | Đủ |
| Schema 8 database | `infra/postgres/checks/verify.psql`, `smoke.psql` (CI job `database`); số bảng xem [database.md](database.md) | Đủ |
| Cách ly tenant và xác thực | `AuthenticationFilterTest`, `JwtVerifierTest`, `RemoteSessionVerifierTest`, `RagposCommonAutoConfigurationTest` (`ragpos-common`); test tenant khác 404 trong từng `*IntegrationTest(s)`; lỗ hổng đã biết F1 (decisions.md) | Service |
| Idempotency ghi tiền / kho | `IdempotencyService`, `operation_requests`; test replay trong `RefundIntegrationTests`, `QrPaymentIntegrationTests`, `ReservationPostgresIntegrationTest`, `ReturnReceiptPostgresIntegrationTest`; e2e [5.9] | Đủ |
| OpenAPI | `*OpenApiTests` ở từng service, `GatewayOpenApiTests` | Service |
| Dữ liệu demo | `scripts/seed-demo.mjs` đang được viết lại, chưa mô tả | Chưa xác nhận |
