# Handoff 11 (T11): order-service, client liên service, gắn khách hàng, feed cho report/inventory

- **Trạng thái:** HOÀN THÀNH. `./mvnw -B test` PASS cả khi có và không có Postgres. Với PG tạm 16.11 (`SALES_TEST_JDBC_URL`): 59 test, 0 lỗi, 0 skip (28 test cũ `DraftOrderIntegrationTests` + 7 test mới chạy trên PG thật).
- **Người thực hiện:** Claude sonnet subagent, nhánh `merge/conflict-pr11-pr15`. Chưa commit.
- **Phạm vi:** chỉ `services/order-service/**` và file này. Không sửa `ManageOrderLifecycle`, `EditDraftOrder`, `CompleteCashOrder`, `CashCheckoutPersistence`, `FindOrder` hay controller cũ.
- **Căn cứ:** 06 §1 D9, §2 bước 1, 2, 3, 6, 7, §3 (T11), §6; 07 (ragpos-common); 09 (inventory), 13 (payment), 08 (customer), 16 (report feed).

## 1. File

| File | Loại | Ghi chú |
|---|---|---|
| `pom.xml` | sửa | thêm `com.ragpos:ragpos-common:0.0.1-SNAPSHOT` |
| `src/main/resources/application.yaml` | sửa | khối `ragpos.security`, `ragpos.outbox`, `order.clients` (mục 4) |
| `adapter/out/client/InventoryHttpClient` | mới | cài `ManageOrderLifecycle.Inventory` (reserve / release / issue) |
| `adapter/out/client/ProductCatalogHttpClient` | mới | cài `EditDraftOrder.ProductCatalog` |
| `adapter/out/client/CustomerHttpClient` | mới | cài `LinkOrderCustomer.Customers` |
| `application/command/LinkOrderCustomer` | mới | lệnh + port `Customers`, `Store` |
| `adapter/out/persistence/OrderCustomerPersistence` | mới | ghi `orders.customer_id` + history `CUSTOMER_SET` |
| `adapter/in/web/OrderCustomerController` | mới | `PUT/GET /api/orders/{id}/customer` |
| `adapter/out/persistence/OrderFeedQueries` | mới | feed hoàn tất + payment-state |
| `adapter/in/web/InternalOrderFeedController` | mới | `/internal/orders/completed`, `/internal/orders/{id}/payment-state` |
| `src/test/resources/application-default.yaml` | mới (test) | JWT secret test, `session-check: local`, internal secret test (cùng mẫu payment) |
| Test mới | mới | `InventoryHttpClientTests`, `ProductAndCustomerHttpClientTests`, `StubServer` (helper), `NewPathsAuthWebTests`, `OrderLoopIntegrationTests` |

`orders.customer_id` đã có trong `infra/postgres/sql/05_sales.sql` (UUID, null được). Không thêm migration.

## 2. Hợp đồng

### 2.1 InventoryHttpClient (khớp 09)
Bean chỉ tạo khi `order.clients.inventory-url` không rỗng (`@ConditionalOnExpression`). Dùng `InternalRestClientFactory` (header `X-Internal-Token`, `X-Source-Service: order-service`) và `X-Tenant-Id` mỗi request.

| Port | Gọi | Kết quả |
|---|---|---|
| `reserve(tenant, order, operationId, items)` | `POST /internal/inventory/reservations`, `Idempotency-Key = operationId` (op `RESERVE_ORDER`), body `{orderId, lines[{orderItemId, productId, quantity}]}` | 2xx có `reservationId` → `Optional.of(id)`. **409 `INSUFFICIENT_STOCK` hoặc `COUNT_LOCKED` → `Optional.empty()`** (từ chối dứt khoát). Mọi lỗi khác (409 mã khác, 4xx/5xx, timeout, body thiếu `reservationId`, sản phẩm không có dòng trong order) → `Unavailable` (order giữ DRAFT đóng băng chờ retry cùng operationId) |
| `release(tenant, order, reservationId)` | `POST .../{rid}/release` body `{"reason":"Order cancelled"}` | 200 → xong (inventory idempotent với RELEASED/EXPIRED). 409 `RESERVATION_COMMITTED` → `Conflict`. Lỗi khác → `Unavailable` |
| `issue(tenant, order, reservationId, operationId)` | `POST .../{rid}/commit` body `{orderId}` | 200 → `stockOperationId` (replay trả cùng giá trị). 409 `ORDER_MISMATCH`/`RESERVATION_NOT_ACTIVE` → `Conflict`. Thiếu `stockOperationId` hoặc lỗi khác → `Unavailable` |

D9: `order_item_id` tra bằng `SELECT product_id, order_item_id FROM order_items WHERE tenant_id=? AND order_id=?` (UNIQUE `(tenant, order, product)`).

### 2.2 ProductCatalogHttpClient
Bean khi `order.clients.product-url` không rỗng; **bắt buộc** `order.clients.product-credential` không rỗng (thiếu thì lỗi khởi động).
- `GET {product}/internal/products/{id}?tenantId={tenant}`, header `X-Internal-Service-Credential: <credential>`. Đúng với `InternalServiceAuthInterceptor` của product (caller `order-service`, regex path theo UUID) và `InternalProductController.getById` (tenant ở query param, trả `ProductSnapshot`).
- Chỉ `status == "ACTIVE"` trả `Optional.of(Product(sku, productName, unitCode, quantityScale, sellingPrice, currency))`. Trạng thái khác (DISCONTINUED, INACTIVE...) hoặc 404 → `Optional.empty()` (`EditDraftOrder` ném `NotFound`). 401/403/5xx/timeout hoặc snapshot thiếu trường → `CatalogUnavailable` (503).

### 2.3 Gắn khách hàng
Xác thực bằng ragpos-common (JWT + kiểm tra session từ xa), `include-paths` chỉ `/api/orders/*/customer`.

- `PUT /api/orders/{orderId}/customer`, body `{"customerId": "<uuid>|null"}`, quyền `sales.order.create`. Trả 200 `{orderId, customerId}`.
  - `customerId` không null: gọi `GET {customer}/internal/customers/{id}` (secret chung + `X-Tenant-Id`). 404 → 404 `CUSTOMER_NOT_FOUND`; status khác `ACTIVE` → 409 `CUSTOMER_INACTIVE`; customer không cấu hình → 503 `CUSTOMER_SERVICE_UNAVAILABLE`; customer lỗi → 503 cùng mã.
  - `null`: xóa liên kết, không gọi customer.
  - Trong 1 transaction `SELECT ... FOR UPDATE` đơn có `created_by = actor` (người khác hoặc tenant khác → 404 `ORDER_NOT_FOUND`), phải `DRAFT` (nếu không 409 `ORDER_NOT_DRAFT`), không có `RESERVE_ORDER` đang PROCESSING (409 `ORDER_RESERVING`, giống `lockDraft`). Giá trị không đổi thì không ghi gì (idempotent). Đổi thì `UPDATE orders SET customer_id` và thêm `order_history(action='CUSTOMER_SET', old_status=new_status='DRAFT', details={customer_id, previous_customer_id})`.
- `GET /api/orders/{orderId}/customer`, quyền `sales.order.read.own` hoặc `sales.order.read.all` (read.own chỉ thấy đơn của mình, giống `OrderController`). 200 `{orderId, customerId}` (customerId có thể null); 404 nếu đơn không thấy được. Mục đích: bù việc `GET /api/orders/{id}` cũ không có `customerId` (06 §3, hệ quả đã biết).

**Nhất quán quyền với đường cũ:** các controller cũ lấy quyền sống từ auth `/api/auth/me`; JWT mà ragpos-common đọc chứa cùng tập `permissions` (cùng tên `sales.order.create`, `sales.order.read.own|all`). Khác biệt: quyền theo JWT cho tới khi hết hạn, nhưng `verify-session` từ xa (BẬT) chặn session bị thu hồi / auth version đổi. Lỗi trả theo `ApiErrorResponse` (`errorCode`), khác `ProblemDetail` của các controller cũ.

### 2.4 Feed nội bộ (shared secret `X-Internal-Token` + `X-Tenant-Id`)
Thiếu/sai secret → 401; thiếu tenant → 403 (ragpos-common). `include-paths` có `/internal/orders/**`.

**`GET /internal/orders/completed?since=&page=&size=`**: đúng cái `SalesFeedClient` của report đọc.
- `since` ISO-8601 Instant, tuỳ chọn (mặc định epoch). Lọc `completed_at >= since` của tenant, `completed_at IS NOT NULL` (gồm COMPLETED, RETURN_PROCESSING, PARTIALLY_RETURNED, RETURNED vì đều là doanh thu đã ghi nhận). Sắp theo `(completed_at, order_id)`. `page` từ 0 (mặc định 0), `size` 1..500 (mặc định 200); sai → 400 `INVALID_PAGE`.
- Body `{items, page, totalPages}`; mỗi item: `{tenantId, orderId, orderNumber, completedAt, currency, totalAmount, paymentId, stockOperationId, items:[{orderItemId, productId, sku, productName, unit, quantity, lineTotalAmount}]}` (camelCase; khớp `SourceFeeds.CompletedOrder`, `unit` khớp alias của `unitCode`).
- Cùng nội dung với payload outbox `OrderCompleted` (snake_case, report đọc cả hai bằng `@JsonAlias`).

**`GET /internal/orders/{orderId}/payment-state`** → `{orderId, orderStatus, paymentId, paymentState}`; 404 `ORDER_NOT_FOUND` nếu không có đơn trong tenant. Quy tắc `paymentState` (đọc bảng của chính order, **không gọi payment**):

| Điều kiện (ưu tiên từ trên xuống) | paymentState | paymentId |
|---|---|---|
| `orders.payment_id` hoặc `paid_at` có giá trị, hoặc status ∈ PAID_PENDING_STOCK, COMPLETED, RETURN_PROCESSING, PARTIALLY_RETURNED, RETURNED, hoặc có op `CASH_CHECKOUT`/`QR_CHECKOUT` SUCCEEDED | `SUCCEEDED` | `orders.payment_id`, nếu null thì `result_data.payment_id` của op |
| Có op `CASH_CHECKOUT` hoặc `QR_CHECKOUT` ở `PROCESSING` (khớp `request_key = orderId` hoặc `orderId:*`); với QR nếu `result_data.expires_at` có và đã qua thì **không tính** (QR đã chết); `expires_at` thiếu hoặc không đọc được thì coi là còn sống (giữ hold) | `PENDING` | `result_data.payment_id` nếu có |
| Còn lại, gồm QR FAILED/EXPIRED, QR PROCESSING đã quá `expires_at`, đơn chưa có thao tác nào | `NONE` | null |

Hợp đồng T12 phải tuân theo để quy tắc đúng: khi tạo QR, ghi `operation_requests(operation_type='QR_CHECKOUT', request_key=<orderId> hoặc <orderId>:<n>, status='PROCESSING', result_data={"payment_id":..., "expires_at":"<ISO>"})`; khi payment báo FAILED/EXPIRED đặt op sang `FAILED`; khi thành công đặt `SUCCEEDED` (và `orders.payment_id` như luồng cash). Cash PROCESSING được coi là PENDING (an toàn: không bao giờ giải phóng hold khi đang thu tiền; hold này vốn đã guarantee).

### 2.5 Outbox relay
Đã kiểm chứng **tương thích**: `CashCheckoutPersistence.complete()` ghi `outbox_events(tenant_id, event_type, schema_version, aggregate_type, aggregate_id, payload, status='PENDING')` và `OutboxRelayScheduler` của ragpos-common đọc đúng các cột `event_id, tenant_id, event_type, schema_version, aggregate_type, aggregate_id, payload, attempt_count, created_at`, lọc `status='PENDING' AND (next_attempt_at IS NULL OR <= now())` rồi cập nhật `status/published_at/attempt_count/next_attempt_at`. Không cần adapter riêng. Test `orderOutboxRowsAreDeliverableByTheCommonRelay` hoàn tất một đơn qua stub inventory rồi chạy relay thật tới stub report: envelope `eventType=OrderCompleted`, `sourceService=order-service`, `aggregateType=Order`, header `X-Tenant-Id` và `X-Internal-Token`, payload `order_id`, và dòng chuyển sang `PUBLISHED`.

Công tắc: `ragpos.outbox.enabled: ${ORDER_OUTBOX_ENABLED:false}`, `target-url: ${REPORT_EVENTS_URL:}`. **Mặc định tắt** (và tắt trong test). Không thể tự động "bật khi URL có giá trị" bằng YAML thuần, nên cần đặt cả hai biến (xem mục 5).

## 3. Kết quả test

| Bộ test | Số | Kết quả | Nội dung |
|---|---|---|---|
| `InventoryHttpClientTests` (stub HTTP) | 4 | PASS | header secret/tenant/Idempotency-Key, `orderItemId` được resolve; 409 INSUFFICIENT_STOCK/COUNT_LOCKED → empty; 409 mã khác, 503, body trống, mất kết nối → Unavailable; release (200, RESERVATION_COMMITTED → Conflict, 5xx); issue (stockOperationId, NOT_ACTIVE → Conflict) |
| `ProductAndCustomerHttpClientTests` (stub HTTP) | 2 | PASS | chỉ ACTIVE, header credential, query `tenantId`, 404 → empty, 401/500 → CatalogUnavailable, thiếu credential → lỗi; customer: header secret + tenant, 404 → empty, 500 → 503 |
| `NewPathsAuthWebTests` (filter thật, không DB) | 5 | PASS | PUT customer: không token 401, thiếu quyền 403, đủ quyền 200; GET cần read.own/all; internal thiếu/sai secret 401, thiếu tenant 403, JWT user không vào được `/internal`; paging sai 400; đường cũ `/api/orders/{id}` vẫn do `AuthProfileClient` xử lý |
| `OrderLoopIntegrationTests` (PG, stub inventory/product/customer/report) | 7 | PASS | confirm tạo reservation (IK = operation_id, orderItemId đúng, header secret) và order sang AWAITING_PAYMENT với reservation_id; hết hàng → Conflict, order giữ DRAFT; catalog chỉ nhận ACTIVE (DISCONTINUED/404 → NotFound, header credential, tenantId); link/clear/GET customer, 404 customer, INACTIVE, người khác 404, không đổi thì không thêm history, đơn đã confirm → 409; feed `since`/`page`/`size`/`totalPages`/cách ly tenant/bỏ draft/shape item; payment-state (NONE, QR sống PENDING + paymentId, QR không expires_at PENDING, QR quá hạn NONE, QR FAILED NONE, cash PROCESSING PENDING, paid SUCCEEDED, QR SUCCEEDED, 404 đơn lạ và khác tenant); relay |
| Test cũ (`DraftOrderIntegrationTests` 28 PG, `OrderControllerTests`, `PaymentHttpClientTests`, `OrderOpenApiTests`, `OrderServiceApplicationTests`, `OrderLineTests`) | 36 | PASS | không sửa file test cũ nào; không cấu hình URL nào thì hành vi cũ giữ nguyên (không có bean client) |

Lệnh: `services/ragpos-common: ./mvnw -q -B install -DskipTests`, rồi `services/order-service: SALES_TEST_JDBC_URL='jdbc:postgresql://127.0.0.1:55432/t11_sales?user=postgres' ./mvnw -B test` (DB `t11_sales` do task tạo; mỗi test tự tạo schema riêng và xóa sau). Không đặt biến thì các test PG skip, phần còn lại PASS.

## 4. Cấu hình `application.yaml`

| Key | Env (mặc định) | Ghi chú |
|---|---|---|
| `ragpos.security.enabled` | `true` | |
| `ragpos.security.jwt-secret` | `JWT_SECRET` (**bắt buộc**, ≥32 byte) | thiếu thì order-service không khởi động |
| `ragpos.security.jwt-issuer` | `JWT_ISSUER` (`ragpos-auth`) | |
| `ragpos.security.internal-secret` | `INTERNAL_AUTH_SECRET` (rỗng) | rỗng thì `/internal/orders/**` luôn 401 và các client nội bộ gửi token rỗng |
| `ragpos.security.auth-base-url` | `AUTHENTICATION_SERVICE_URL` (`http://localhost:8081`) | dùng chung biến với `AuthProfileClient`; kiểm tra session từ xa |
| `ragpos.security.include-paths` | `/api/orders/*/customer,/internal/orders/**` | đường dẫn cũ giữ cơ chế cũ |
| `ragpos.security.public-paths` | `/actuator/**,/error,/v3/api-docs/**,/swagger-ui/**,/swagger-ui.html` | giữ Swagger mở như trước |
| `ragpos.outbox.enabled` | `ORDER_OUTBOX_ENABLED` (`false`) | |
| `ragpos.outbox.target-url` | `REPORT_EVENTS_URL` (rỗng) | vd `http://report-service:8085/internal/events` |
| `ragpos.outbox.source-service` | `order-service` | |
| `order.clients.inventory-url` | `INVENTORY_SERVICE_URL` (rỗng) | rỗng = không có bean `InventoryHttpClient` |
| `order.clients.product-url` | `PRODUCT_SERVICE_URL` (rỗng) | rỗng = không có `ProductCatalogHttpClient` |
| `order.clients.product-credential` | `ORDER_PRODUCT_CREDENTIAL` (rỗng) | bắt buộc khi có product-url |
| `order.clients.customer-url` | `CUSTOMER_SERVICE_URL` (rỗng) | rỗng = gắn customer trả 503 (chỉ `null` vẫn dùng được) |

`SWAGGER_ENABLED` và `paths-to-exclude: /internal/**` giữ nguyên. Các endpoint mới ở `/api/orders/{id}/customer` hiện trong OpenAPI, `/internal/**` thì không.

## 5. Needs from T17

1. **compose\*.yaml, order-service** (compose phải build order-service từ `services/Dockerfile`, vì nay phụ thuộc ragpos-common; Dockerfile riêng của service sẽ lỗi resolve dependency; CI cũng phải `mvn install` ragpos-common trước):
   - `JWT_SECRET` (**bắt buộc**), `JWT_ISSUER` (tuỳ chọn), `INTERNAL_AUTH_SECRET` (cùng giá trị mọi service), `AUTHENTICATION_SERVICE_URL=http://authentication-service:8081` (đã có cho `AuthProfileClient`);
   - `INVENTORY_SERVICE_URL=http://inventory-service:8082`, `PRODUCT_SERVICE_URL=http://product-service:8086`, `CUSTOMER_SERVICE_URL=http://customer-service:8087`;
   - `ORDER_PRODUCT_CREDENTIAL=<secret>`;
   - `ORDER_OUTBOX_ENABLED=true` và `REPORT_EVENTS_URL=http://report-service:8085/internal/events`.
2. **product-service (cần cho T17):** thêm credential của order vào credential map: `product.internal-auth.credentials.order-service=<cùng giá trị ORDER_PRODUCT_CREDENTIAL>` (biến tương ứng trong compose của product, vd `PRODUCT_INTERNAL_AUTH_CREDENTIALS_ORDER_SERVICE`). Khóa phải đúng là `order-service`, giá trị phải khác credential của inventory (verifier từ chối credential trùng giữa các service). Không cần sửa code product.
3. **inventory-service:** `ORDER_SERVICE_URL=http://order-service:8083` để scheduler hết hạn gọi được `payment-state`; `INTERNAL_AUTH_SECRET` cùng giá trị.
4. **payment-service:** `ORDER_SERVICE_URL=http://order-service:8083` cho callback `payment-result` (T12 cài phía order).
5. **Gateway:** không route `/internal/**`. Route `/api/orders/**` đã có thì `PUT/GET /api/orders/{id}/customer` đi qua sẵn.
6. **Migration:** không cần. Quyền `customer.manage`, `product.*` thuộc auth 003 (T17).

## 6. Vấn đề còn mở / phát hiện

1. **Hai cơ chế xác thực song song trong order** (cũ: `/api/auth/me` cho đường cũ; mới: JWT cục bộ cộng `verify-session` cho `/api/orders/*/customer`). Hành vi nhất quán về quyền và session, nhưng mỗi request ở đường mới gọi auth một lần (chưa cache, như 07 §7.2).
2. **Relay phải bật bằng hai biến** (`ORDER_OUTBOX_ENABLED` và `REPORT_EVENTS_URL`) vì YAML không điều kiện được theo "URL rỗng". Nếu bật mà URL rỗng thì mỗi lượt relay thất bại và backoff (chỉ ghi log WARN), không mất dữ liệu.
3. `ProductCatalogHttpClient` và `InventoryHttpClient` không có retry; `Unavailable` được xử lý bởi luồng confirm/recover có sẵn (retry cùng operationId, `Idempotency-Key` ổn định).
4. Giữa `payment-state` và cash đang PROCESSING: map thành PENDING (nghiêm ngặt hơn mô tả "live QR hoặc đã thu"). Bảo thủ có chủ đích; nếu PM muốn NONE thì đổi 1 điều kiện trong `OrderFeedQueries.live`.
5. Khách hàng `INACTIVE` bị từ chối khi gắn (409 `CUSTOMER_INACTIVE`); thiết kế 06 không nói rõ, đây là quyết định của executor. `customerId` đã gắn không bị bỏ nếu sau đó customer bị vô hiệu.
6. `customerId` vẫn **không** có trong `GET /api/orders/{id}` cũ (không sửa `FindOrder`); dùng `GET /api/orders/{id}/customer`.
7. Repository `@Repository` bọc `IllegalArgumentException` thành `InvalidDataAccessApiUsageException`, nên validate `page/size` được làm ở controller (`OrderFeedQueries.MAX_PAGE_SIZE`), không ở repository.

## Kiểm chứng của điều phối (Claude Opus, 2026-12-16)
- Chạy lại trên DB sạch `coord_sales`: **59/59 PASS, 0 skip**. Ngoài file mới, chỉ sửa `pom.xml` (thêm ragpos-common) và `application.yaml`.
- Chấp nhận các quyết định của executor: cash PROCESSING tính là PENDING (thận trọng hơn với scheduler hết hạn); khách hàng INACTIVE trả 409 `CUSTOMER_INACTIVE`.
