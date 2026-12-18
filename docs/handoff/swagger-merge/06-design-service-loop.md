# Handoff 06: Thiết kế vòng order, customer, payment, product, inventory, report

- **Trạng thái:** Đã có thiết kế. Đang chờ PM chốt các mục PM-DECISION (§5).
- **Người thực hiện:** Claude Opus (Plan agent, chỉ đọc mã nguồn), nhánh `merge/conflict-pr11-pr15` @ 6cf9cc3, tham chiếu `af5194d`. Claude Opus (điều phối) đã kiểm chứng: `infra/postgres/sql` của hai nhánh giống hệt nhau (diff rỗng); các bảng `stock_reservations`, `return_receipts`, `refunds`, `payment_notifications`, `return_requests`, `inbox_events`, `daily_revenue` đều đã có; các port `ManageOrderLifecycle.Inventory`, `EditDraftOrder.ProductCatalog`, `CashPayment.Inventory` có tồn tại nhưng chưa được cài đặt.
- **Cổng:** auth 8081, inventory 8082, order 8083, report 8085, product 8086, customer 8087, payment 8088.

## 0. Khác biệt giữa hai nhánh

| Hạng mục | Nhánh này (main) | af5194d |
|---|---|---|
| Persistence | JdbcClient, SQL viết tay | JPA (report dùng JdbcTemplate) |
| Xác thực người dùng | `AuthProfileClient` gọi `/api/auth/me` mỗi request, nên session đã bị thu hồi sẽ bị chặn ngay | `JwtVerifier` HS256 kiểm tra cục bộ (claim `user_id`/`tenant_id`/`role`/`permissions`/`sid`) |
| Xác thực nội bộ | auth dùng `X-Internal-Secret`. inventory/product dùng `X-Internal-Service-Credential` với credential map và allowlist theo service gọi. order→payment dùng `Bearer PAYMENT_INTERNAL_TOKEN` | Một secret dùng chung `X-Internal-Token`. Tenant/actor lấy từ header. `X-Source-Service` do bên gọi tự khai |
| Schema | `infra/postgres/sql/*` | Giống hệt. Riêng `initdb/10-ragpos.sh` của af5194d tự chạy các migration |
| Order | draft, confirm, cancel, thu tiền mặt. Port Inventory/ProductCatalog chưa có cài đặt. `complete()` ghi outbox `OrderCompleted` kiểu snake_case | Đủ: customer, QR, trả hàng, feed |
| Payment | Chỉ tiền mặt (Bearer). Port `CashPayment.Inventory.guarantee` chưa có cài đặt | QR mock VietQR, webhook HMAC, refund, outbox |
| Inventory | phiếu kho, kiểm kê, cảnh báo, outbox và relay riêng. Chưa có reservation và return receipt | Có cả hai |
| Report | Skeleton | inbox, ingest, reconciliation, views, snapshot, CSV |
| Customer | Không có | Service riêng |
| Docker | Build context riêng cho từng service | `services/Dockerfile` build từ gốc repo, cài ragpos-common trước |

## 1. Điểm không tương thích và cách xử lý

**D1. Xác thực nội bộ (PM-DECISION 1)**
- ragpos-common bổ sung chế độ **credential map**:
  - Cấu hình `ragpos.security.internal-credentials.<service-id>`, header `X-Internal-Service-Credential`.
  - Danh tính lấy từ credential, không tin `X-Source-Service`.
  - Annotation `@InternalCaller({...})` do `PermissionInterceptor` kiểm tra.
- `InternalRestClientFactory` gửi `own-credential` kèm `X-Tenant-Id`/`X-Actor-User-Id`.
- Secret dùng chung chỉ còn là fallback khi map rỗng.

**D2. Phạm vi filter**
- Thêm `ragpos.security.enabled` (mặc định false) và `ragpos.security.include-paths`.
- customer và report: bật cho mọi đường dẫn.
- order, payment, inventory: chỉ bật cho các đường dẫn mới; đường dẫn cũ giữ cơ chế cũ.
- Controller mới nhận `AuthenticatedPrincipal`. Nếu thiếu include-path thì endpoint trả 401 (fail-closed).

**D3. Session bị thu hồi (PM-DECISION 2)**
- Kiểm tra JWT cục bộ, sau đó nếu `ragpos.security.session-check=remote` thì gọi `POST {auth}/internal/auth/verify-session` (`X-Internal-Secret`).
- Body: `{sessionId, userId, tenantId, userAuthVersion, tenantAuthVersion}`. Cần đọc thêm claim `user_auth_version` và `tenant_auth_version`.

**D4. Trùng bean và xử lý lỗi**
- Mọi `@Bean` của ragpos-common đặt tiền tố `ragpos…`, vì inventory/product đã có `globalExceptionHandler` và `outboxRelayScheduler`.
- `GlobalExceptionHandler` đầy đủ là opt-in (`ragpos.web.global-exception-handler.enabled`, bật cho customer/report), để không biến `ResponseStatusException` thành lỗi 500.
- `DomainExceptionHandler` luôn bật, chỉ xử lý `DomainException`.
- `JwtVerifier` chỉ tạo khi `ragpos.security.enabled=true`.

**D5. Outbox**
- order và payment dùng `OutboxPublisher` cùng `OutboxRelayScheduler` của ragpos-common, gửi tới `report /internal/events`.
- Inventory **bắt buộc** đặt `ragpos.outbox.enabled=false`, vì nó đã có relay riêng.
- `OrderCompleted` giữ kiểu snake_case; report đọc bằng `@JsonAlias`. `RefundSucceeded` dùng camelCase.

**D6. Tiền**
- `BigDecimal`, NUMERIC(18,2), CHAR(3).
- Ở biên API: từ chối số tiền quá 2 chữ số thập phân, không làm tròn ngầm.
- Hoàn tiền một dòng = `line_total × qty_trả / qty_bán` (HALF_UP). Lần trả cuối của dòng lấy phần còn lại để tổng khớp. Dùng `MoneyMath`.

**D7. Idempotency**
- Code mới dùng `IdempotencyService` (bảng `operation_requests`); code cũ giữ nguyên.
- Lần bị từ chối không được lưu lại, nên gọi lại cùng key sẽ chạy lại logic. Chấp nhận được.

**D8. Migration**
- Chỉ thêm `infra/postgres/migrations/auth_db/003_customer_product_permissions.sql`:
  - `customer.manage` cho OWNER và MANAGER;
  - `product.manage`, `product.read`, `product.export` nếu chưa có (PM-DECISION 7).
- **Không** port `sales_db/002_discount_policies.sql`.

**D9. order_item_id khi reserve**: `InventoryHttpClient` tự tra `order_item_id` qua UNIQUE `(tenant_id, order_id, product_id)`. Không sửa `ManageOrderLifecycle`.

**D10. QR và tiền mặt chạy song song**
- **Sửa tối thiểu** `CashPaymentPersistence.hasPending`: thêm điều kiện `OR EXISTS payments(method='QR', status='PENDING', expires_at>now())` cho cùng tenant/order.
- Code QR mới dùng chung advisory lock `hashtextextended(tenant||':'||order)`.

**D11. Bảo vệ reservation khỏi hết hạn**
- Thu tiền mặt: payment gọi `guarantee`, inventory ghi `operation_requests` với type `GUARANTEE_RESERVATION`. Scheduler bỏ qua reservation đã được guarantee.
- QR: scheduler hỏi order `/internal/orders/{id}/payment-state`. Nếu PENDING, SUCCEEDED, hoặc không liên lạc được order thì không giải phóng.

**D12. Kiểm kê**
- reserve bị chặn khi sản phẩm đang trong phiên kiểm kê (409 `COUNT_LOCKED`). commit SALE_OUT không bị chặn; executor phải xác minh lại với `StockCountPolicy`.
- Khoá balance theo `product_id` tăng dần, `FOR UPDATE`, `version+1`.

## 2. Trình tự cả vòng
Ký hiệu: [U] = JWT (kiểm tra session từ xa nếu bật); [C:x] = credential nội bộ của service x; [B] = Bearer `PAYMENT_INTERNAL_TOKEN`; IK = Idempotency-Key.

1. **Gắn khách hàng.**
   - `PUT /api/orders/{id}/customer {customerId|null}` [U, `sales.order.create`]. Chỉ áp dụng cho đơn DRAFT, người gọi phải là người tạo đơn.
   - order gọi `GET customer /internal/customers/{id}` [C:order] với `X-Tenant-Id`. Customer khác tenant trả 404, order trả `CUSTOMER_NOT_FOUND`.
   - order ghi `orders.customer_id` và history `CUSTOMER_SET`.
2. **Thêm hàng.** `EditDraftOrder` dùng `ProductCatalogHttpClient` gọi `GET product /internal/products/{pid}?tenantId=` [C:order]. Chỉ nhận sản phẩm ACTIVE.
3. **Xác nhận đơn.**
   - `InventoryHttpClient.reserve` gọi `POST inventory /internal/inventory/reservations` [C:order], IK = op `RESERVE_ORDER`, body `{orderId, lines[{orderItemId, productId, quantity}]}`.
   - Kết quả: 201 `{reservationId, expiresAt}`; 409 `INSUFFICIENT_STOCK`/`COUNT_LOCKED` → empty; lỗi khác → Unavailable.
   - Nếu order đã có hold ACTIVE thì trả lại đúng hold đó.
4. **Thu tiền mặt.**
   - order gọi `POST payment /internal/payments/cash` [B]. payment gọi `POST inventory /internal/inventory/reservations/{rid}/guarantee` [C:payment]; 200 → true, 409 → false.
   - order gọi `POST inventory .../{rid}/commit` [C:order], IK = op `CASH_CHECKOUT`. Inventory ghi SALE_OUT và trả `{stockOperationId, lines[{orderItemId, productId, transactionId}]}`.
   - order `complete()` ghi outbox `OrderCompleted`.
5. **Thanh toán QR.**
   - `POST /api/orders/{id}/payments/qr` [U, IK]. order gọi `POST payment /internal/qr-payments` [C:order], IK = op `QR_CHECKOUT`.
   - payment khoá advisory, kiểm tra trạng thái, ghi `payments(method=QR, PENDING, MOCK_VIETQR, qr_payload, expires_at)`.
   - Mô phỏng thanh toán: `POST /api/payments/{pid}/mock/confirm|fail` [U] (khi `PAYMENT_MOCK_ENABLED`). Webhook `POST /api/payments/webhooks/{provider}` là public, kiểm tra `X-Signature` HMAC-SHA256 của raw body, dedupe theo `payment_notifications`.
   - Thành công: `OrderPaymentNotifier` gọi `POST order /internal/orders/{id}/payment-result` [C:payment]. order chuyển PAID_PENDING_STOCK, gọi issue rồi `complete`.
   - Dự phòng: `GET /api/orders/{id}/payment-status` và `PendingStockRetryScheduler`.
   - Hủy QR: `POST /api/orders/{id}/payments/qr/cancel` gọi `/internal/qr-payments/{pid}/expire`.
6. **Hủy đơn.** `closeUnpaid` [B] (bị chặn nếu QR đang pending), sau đó `POST inventory .../{rid}/release` [C:order]. Đã RELEASED/EXPIRED → 200; COMMITTED → 409.
7. **Hold hết hạn.** `ReservationExpiryScheduler` chạy mỗi 30 giây, mỗi lượt tối đa 50 bản ghi, bỏ qua bản đã guarantee. Gọi `GET order /internal/orders/{oid}/payment-state` [C:inventory]. Chỉ đặt EXPIRED khi trạng thái là NONE và đơn đang AWAITING_PAYMENT hoặc CANCELLED.
8. **Report ingest.** Relay của order và payment gửi `POST report /internal/events` [C:x] với `EventEnvelope`. Report ghi `inbox_events` (unique tenant/source/event_id), cập nhật `report_orders`, `daily_revenue`, `daily_product_revenue`.
9. **Trả hàng.**
   - `POST /api/returns` [U, `sales.return.create`, IK]: khoá các dòng gốc, tổng trả cộng dồn không vượt số đã bán.
   - `POST /api/returns/{id}/approve` [U, `sales.return.approve`]: tính tiền hoàn theo D6, đơn chuyển RETURN_PROCESSING.
   - Nếu có tiền hoàn: `POST payment /internal/refunds` [C:order], IK = `return:{returnId}`. payment kiểm tra `refunded + reserved ≤ amount`. Cash/mock → SUCCEEDED ngay, ghi outbox `RefundSucceeded`. Kết quả bất đồng bộ qua `POST order /internal/returns/{id}/refund-result` [C:payment].
   - `POST /api/returns/{id}/reject`.
10. **Nhập kho hàng trả.**
    - `POST /api/inventory/return-receipts` [U, `inventory.return.receive`, IK, op `RETURN_IN`].
    - inventory gọi `GET order /internal/returns/{id}` [C:inventory], tìm SALE_OUT gốc, ghi `return_receipts`, ghi RETURN_IN cho phần bán được.
    - Cuối transaction: `POST order /internal/returns/{id}/stock-received` (số cộng dồn, idempotent). Trả hàng COMPLETED khi hoàn tiền xong và hàng đã nhận. Đơn chuyển PARTIALLY_RETURNED hoặc RETURNED.
11. **Reconciliation** (mỗi 5 phút): `GET order /internal/orders/completed?since=&page=` và `GET payment /internal/refunds/succeeded?since=&page=` [C:report], ghi vào inbox với `source_channel=RECONCILIATION`.
12. **Xem báo cáo** [U, `report.view`/`report.export`]: `/api/reports/revenue|products`, snapshots, exports, file CSV.

## 3. Thay đổi theo service

- **ragpos-common** (mới, port từ af5194d qua `git show`):
  - Thêm `InternalCaller`, `InternalCredentialVerifier` (so sánh hằng thời gian; credential trùng giữa hai service thì từ chối), `RemoteSessionVerifier`, `DomainExceptionHandler`.
  - Sửa `SecurityProperties`, `AuthenticationFilter`, `RagposCommonAutoConfiguration` (điều kiện, tiền tố bean), `InternalRestClientFactory`, `PermissionInterceptor`.
- **customer-service** (mới): port nguyên trạng, cộng `OpenApiConfig`.
  - Cổng 8087, `ragpos.security.enabled=true`, springdoc `${SWAGGER_ENABLED:true}`, `paths-to-exclude: /internal/**`.
  - `/api/customers` (quyền `customer.manage` hoặc `sales.order.create`); `/internal/customers/{id}` với `@InternalCaller("order-service")`.
- **inventory-service**
  - File mới: `InternalReservationController`, `ManageReservations`, `ReservationStore`, `JdbcReservationStore`, `ReservationExpiryScheduler`, `SalesHttpClient`, `ReturnReceiptController`, `ReceiveReturn`, `JdbcReturnReceiptStore`.
  - File có sẵn phải sửa: `InternalServiceAuthInterceptor` (allowlist order/payment cho reservations), `pom.xml`, `application.yaml` (`ragpos.security.include-paths: /api/inventory/return-receipts/**,/internal/inventory/reservations/**`; `ragpos.outbox.enabled=false`; `RESERVATION_HOLD_MINUTES:15`).
- **order-service**
  - T11: `InventoryHttpClient`, `ProductCatalogHttpClient`, `CustomerHttpClient` (đều `@ConditionalOnProperty`), `OrderCustomerController`, `LinkOrderCustomer`, `OrderCustomerPersistence`, `InternalOrderFeedController`, `OrderFeedQueries`.
  - T12: `OrderQrCheckoutController`, `QrCheckout`, `QrCheckoutPersistence`, `PaymentQrClient`, `InternalPaymentResultController`, `PendingStockRetryScheduler`.
  - T15: `ReturnController`, `InternalReturnController`, `ManageReturns`, `ReturnPersistence`, `PaymentRefundClient`.
  - File có sẵn chỉ sửa `pom.xml` và `application.yaml`.
  - **Không sửa** `ManageOrderLifecycle`, `CompleteCashOrder`, `CashCheckoutPersistence`, `FindOrder`. Hệ quả đã biết: `customerId` không có trong `GET /api/orders/{id}` cũ.
- **payment-service**
  - T13: `QrPaymentController`, `InternalQrPaymentController`, `QrPayments`, `JdbcQrPaymentStore`, `MockVietQrProvider`, `PaymentProviderPort`, `OrderPaymentNotifier`, `InventoryGuaranteeClient`, `QrExpiryScheduler`.
  - T14: `InternalRefundController`, `Refunds`, `JdbcRefundStore`.
  - File có sẵn phải sửa: `CashPaymentPersistence.hasPending` (D10), `pom.xml`, `application.yaml`.
- **report-service**: port từ af5194d, giữ `OpenApiConfig`; thêm `@JsonAlias` (D5); `DefaultTenantAdapter` (PM-DECISION 4); client dùng `InternalRestClientFactory`; `@InternalCaller({"order-service","payment-service"})` cho `/internal/events`.
- **product-service**: không sửa code, chỉ thêm credential trong compose.
- **Hạ tầng (T17)**:
  - compose*: thêm customer và product, chuyển build sang `services/Dockerfile` cho các service dùng ragpos-common, thêm env JWT/credential/secret.
  - `.env.example`.
  - Gateway: route `/api/customers|products|categories|payments|returns|reports/**` và api-docs của customer.
  - CI `verify.yml`.
  - `initdb/10-ragpos.sh`, migration auth 003, `checks/verify.psql`.

## 4. Task
| Task | Phạm vi | Phụ thuộc | Tiêu chí nghiệm thu | Rủi ro | Người làm |
|---|---|---|---|---|---|
| T07 | services/ragpos-common/** | — | Unit test cho filter include, credential map, `@InternalCaller` 403, JWT 401, session từ xa, không trùng bean; `mvn install` PASS | Cao | Claude opus |
| T08 | services/customer-service/** | T07 | Port test af5194d, test OpenApi; truy cập khác tenant → 404 | Thấp | Codex high |
| T09 | inventory: reservation, interceptor, pom, yaml | T07 | Test PG cho reserve, idempotency, 409, concurrency, release, commit, guarantee, expiry; bộ test cũ PASS | Cao | Claude opus |
| T10 | inventory: return receipt | T09 (+ hợp đồng T15) | Test PG cho RETURN_IN, nhận vượt 409, rollback | TB | Claude sonnet |
| T11 | order: client, customer, feed, pom, yaml | T07, T09 | Test PG cho confirm→reserve, chỉ nhận ACTIVE, gán customer, feed, payment-state; bộ test cũ PASS | TB | Claude sonnet |
| T12 | order: QR | T11, T13 | QR khi đang cash PROCESSING → 409; callback chỉ tạo 1 OrderCompleted; scheduler phục hồi | Cao | Claude opus |
| T13 | payment: QR, hasPending, pom, yaml | T07 | HMAC sai → 401, dedupe, QR pending chặn cash, hết hạn, guarantee false; bộ test cũ PASS | Cao | Claude opus |
| T14 | payment: refund | T13 | Hoàn vượt số thu → 409, IK, payload outbox, feed | TB | Claude sonnet |
| T15 | order: trả hàng | T11, T14 | Tổng cộng dồn, phần dư chia tỷ lệ, refund, stock-received, trạng thái đơn | Cao | Claude opus |
| T16 | services/report-service/** | T07 | Port test; ingest snake_case; refund đến trước order; CSV | TB | Codex high |
| T17 | compose*, .env.example, Dockerfile, gateway, CI, initdb, auth 003 | T07; lượt cuối sau T08–T16 | `docker compose config`, build image, migration chạy lại được, test gateway | TB | Codex medium |
| T18 | scripts/e2e + handoff | tất cả | E2E cash/QR/trả hàng/report | TB | Claude sonnet |
| T19 | chỉ review | tất cả | auth, HMAC, race, idempotency, fail-closed | — | Claude opus |

Các nhóm chạy song song (file không chồng nhau): {T08, T09, T13, T16}, rồi {T10, T11, T14}, rồi {T12, T15}.

## 5. PM-DECISION
1. Xác thực nội bộ cho code mới: credential map theo từng service gọi (đề xuất) hay secret dùng chung như af5194d.
2. Kiểm tra session từ xa qua `verify-session` (đề xuất bật) hay chỉ kiểm tra JWT cục bộ.
3. `initdb/10-ragpos.sh` tự chạy migration (đề xuất đồng ý).
4. Report dùng mặc định `Asia/Ho_Chi_Minh` và `VND` (đề xuất), không sửa auth.
5. Chưa làm `/reopen`: đơn có hold hết hạn thì hủy và tạo lại; `RESERVATION_HOLD_MINUTES=15`.
6. QR báo thành công muộn (đơn đã đóng hoặc QR đã hết hạn) → đánh dấu `REJECTED`, xử lý tay.
7. Seed thêm quyền `product.*` trong migration auth 003 (lỗi sẵn có trên main).

Web UI (màn hình QR, trả hàng, khách hàng, báo cáo) nằm ngoài phạm vi.

## 6. PM đã chốt (2026-12-16), ghi đè lên đề xuất ở trên
1. **Xác thực nội bộ: SECRET DÙNG CHUNG như af5194d** (không dùng credential map).
   - Code mới (mọi endpoint `/internal/**` mới và mọi client mới) dùng cơ chế shared secret có sẵn trong ragpos-common: header `X-Internal-Token`, biến `INTERNAL_AUTH_SECRET`, cùng `X-Tenant-Id`/`X-Actor-User-Id`/`X-Source-Service`.
   - `@InternalCaller` **không làm**. Ai giữ secret thì gọi được mọi endpoint nội bộ mới.
   - Cơ chế cũ giữ nguyên: interceptor credential map của inventory/product, Bearer giữa order và payment, `X-Internal-Secret` của auth.
   - Hệ quả (Claude điều phối quyết định): trong `WebMvcConfig` của inventory, **loại `/internal/inventory/reservations/**` khỏi interceptor cũ**. Nhánh này do filter secret chung của ragpos-common bảo vệ. Như vậy D1 và `InternalServiceAuthInterceptor` không cần sửa allowlist.
   - Khi order gọi `GET product /internal/products/{id}` (endpoint cũ) thì vẫn dùng credential map cũ (`X-Internal-Service-Credential`). Order cần một credential cấu hình trong product.
2. **Kiểm tra session từ xa: BẬT** (D3 giữ nguyên).
3. initdb tự chạy migration: ĐỒNG Ý.
4. Report dùng mặc định `Asia/Ho_Chi_Minh` và `VND`: ĐỒNG Ý.
5. Không làm `/reopen`, hold 15 phút. QR báo thành công muộn thì đánh dấu REJECTED: ĐỒNG Ý.
6. Seed quyền `product.*` và `customer.manage` trong auth 003: ĐỒNG Ý.
