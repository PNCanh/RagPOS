# Handoff 13 (T13): payment-service, thanh toán QR, hasPending, guarantee

- **Trạng thái:** HOÀN THÀNH về code. `./mvnw -q -B test` PASS. **Chưa chạy được test Postgres**: máy không có Docker hoặc Postgres, `PAYMENT_TEST_JDBC_URL` chưa đặt, nên 16 test PG (8 cũ + 8 mới) bị skip. Cần chạy lại khi có DB (xem §5).
- **Người thực hiện:** Claude opus subagent, nhánh `merge/conflict-pr11-pr15`. Chưa commit.
- **Căn cứ:** 06 §1 D10, D11; §2 bước 4, 5, 6; §3 payment; §4 T13; §6 (shared secret, không có `@InternalCaller`). API ragpos-common theo 07.
- **Tham chiếu:** logic port từ `af5194d` (`PaymentService`, `MockVietQrProvider`, `PaymentController`). Persistence viết lại bằng `JdbcClient` trên các bảng `payments` và `payment_notifications` hiện có (`infra/postgres/sql/06_payment.sql`), cùng `operation_requests`. **Không thêm migration, không dùng JPA.**

## 1. File

| File | Loại | Ghi chú |
|---|---|---|
| `pom.xml` | sửa | thêm `com.ragpos:ragpos-common:0.0.1-SNAPSHOT` |
| `src/main/resources/application.yaml` | sửa | thêm khối `ragpos.*` (§4). Giữ nguyên springdoc `${SWAGGER_ENABLED:true}` và `paths-to-exclude: /internal/**` |
| `adapter/out/persistence/CashPaymentPersistence.java` | sửa tối thiểu (D10) | `hasPending` thêm `OR EXISTS (payments QR PENDING, expires_at > now())` cùng tenant/order. Không sửa chỗ nào khác |
| `application/command/QrPayments.java` | mới | điều phối: validate, kiểm chữ ký, mock, gọi notifier sau commit. Port `Store`, `OrderNotifier` |
| `application/command/QrExpiryScheduler.java` | mới | mỗi `ragpos.payment.qr-expiry.interval-ms` (30s), mỗi lượt tối đa 100 dòng, `FOR UPDATE SKIP LOCKED` |
| `application/port/out/PaymentProviderPort.java` | mới | `name`, `createQrSession`, `verifySignature` |
| `application/query/PaymentView.java`, `WebhookResult.java` | mới | DTO |
| `adapter/out/provider/MockVietQrProvider.java` | mới | payload EMVCo/VietQR kèm CRC16, HMAC-SHA256 hex, so sánh hằng thời gian (`MessageDigest.isEqual`). Secret rỗng thì mọi chữ ký đều bị từ chối |
| `adapter/out/persistence/JdbcQrPaymentStore.java` | mới | mọi transaction của QR |
| `adapter/out/client/OrderPaymentNotifier.java` | mới | đẩy kết quả sang order (§2.4) |
| `adapter/out/client/InventoryGuaranteeClient.java` | mới | cài đặt `CashPayment.Inventory` (§2.5) |
| `adapter/in/web/InternalQrPaymentController.java` | mới | `/internal/qr-payments` |
| `adapter/in/web/QrPaymentController.java` | mới | `/api/payments` |
| `src/test/resources/application-default.yaml` | mới (test) | JWT secret test, `session-check: local`, internal secret test, tắt scheduler. Profile `default` nên áp dụng cả cho context mà test cũ tự khởi động lại (`CashPaymentIntegrationTests`). Không sửa file test cũ nào |
| `src/test/.../QrPaymentsTests.java`, `PaymentHttpClientsTests.java`, `QrPaymentWebTests.java`, `QrPaymentIntegrationTests.java` | mới (test) | §5 |

Không sửa: `InternalPaymentController` (`/internal/payments/**` vẫn dùng Bearer `PAYMENT_INTERNAL_TOKEN`), `CashPayment`, `OpenApiConfig`.

## 2. Hợp đồng

Lỗi nghiệp vụ trả theo `ApiErrorResponse` của ragpos-common: `{status, errorCode, message, fieldErrors, timestamp}`.

`PaymentView` (dùng cho mọi response thanh toán):

```json
{"paymentId":"uuid","tenantId":"uuid","orderId":"uuid","method":"QR|CASH",
 "status":"PENDING|SUCCEEDED|FAILED|EXPIRED|REFUND_PENDING|REFUNDED",
 "amount":45000.00,"currency":"VND","cashReceived":null,"providerName":"MOCK_VIETQR",
 "providerTransactionId":"MQR-<paymentId>","qrPayload":"000201010212...6304ABCD",
 "expiresAt":"2026-12-16T02:10:00Z","paidAt":null,"createdAt":"..."}
```

### 2.1 Nội bộ, cho T12 (order QR)

Xác thực bằng ragpos-common: header `X-Internal-Token: ${INTERNAL_AUTH_SECRET}` và `X-Tenant-Id` (bắt buộc). `X-Actor-User-Id` tùy chọn. Dùng `InternalRestClientFactory.forBaseUrl(PAYMENT_SERVICE_URL)` cùng `tenantHeaders(tenant, actor)`. Thiếu hoặc sai secret → 401 `INVALID_INTERNAL_TOKEN`. Thiếu tenant → 403 `TENANT_REQUIRED`.

**`POST /internal/qr-payments`**
- Header `Idempotency-Key` **bắt buộc**, tối đa 128 ký tự. Đề xuất order dùng op id `QR_CHECKOUT`.
- Body: `{orderId, reservationId, amount, currency, actorId}`. Thiếu `actorId` thì lấy `X-Actor-User-Id`. `currency` rỗng → `VND`.
- Luôn trả 201 với `PaymentView`, kể cả khi replay hoặc dùng lại QR đang mở.
- Bước xử lý, trong một transaction:
  1. `IdempotencyService`, `operation_type='QR_PAYMENT_CREATE'`, hash gồm actor và `{orderId, reservationId, amount, currency}`.
  2. Khoá advisory `pg_advisory_xact_lock(hashtextextended(tenant||':'||order, 0))`, **đúng khoá của `CashPaymentPersistence.lockOrder`**.
  3. Đã có payment `paid_at` → 409 `PAYMENT_ALREADY_COLLECTED`.
  4. Có `CLOSE_UNPAID` SUCCEEDED → 409 `ORDER_CLOSED`.
  5. Có `COLLECT_CASH` đang PROCESSING hoặc NEEDS_RECONCILIATION → 409 `CASH_PAYMENT_PENDING`.
  6. QR PENDING đã quá hạn → đặt EXPIRED (không báo order).
  7. Còn QR PENDING chưa hết hạn: cùng amount và currency → trả lại chính QR đó; khác → 409 `QR_PAYMENT_PENDING`.
  8. Ghi `payments(method=QR, status=PENDING, provider_name=MOCK_VIETQR, provider_transaction_id=MQR-<id>, qr_payload, expires_at=now+PAYMENT_QR_EXPIRY_MINUTES)`.
- Lỗi 400: `IDEMPOTENCY_KEY_REQUIRED`, `VALIDATION_ERROR` (thiếu id), `INVALID_AMOUNT` (≤0, quá 2 chữ số thập phân, quá 16 chữ số; không làm tròn), `INVALID_CURRENCY`.
- Cùng key nhưng khác nội dung → 409 `IDEMPOTENCY_KEY_REUSED`. Lần bị từ chối không lưu lại, nên gọi lại sẽ chạy lại logic (D7).

**`GET /internal/qr-payments/{paymentId}`** → 200 `PaymentView`, hoặc 404 `PAYMENT_NOT_FOUND` (kể cả khác tenant). QR PENDING đã quá hạn sẽ được đặt EXPIRED khi đọc và order được báo. Đây là đường **poll/reconcile** cho order.

**`POST /internal/qr-payments/{paymentId}/expire`**: hủy QR khi order hủy (`/api/orders/{id}/payments/qr/cancel`).
- PENDING → EXPIRED, trả 200 và báo order.
- Đã EXPIRED hoặc FAILED → 200 (idempotent).
- SUCCEEDED, REFUND_* → 409 `PAYMENT_NOT_PENDING`.
- Không phải QR → 400 `NOT_QR`; không có → 404.
- Lưu ý: `closeUnpaid` (Bearer) **bị chặn khi QR còn PENDING và chưa hết hạn** (D10). Order phải gọi `expire` trước rồi mới `close-unpaid`.

### 2.2 Callback sang order (T12 phải cài đặt)

`POST {ORDER_SERVICE_URL}/internal/orders/{orderId}/payment-result`
- Header: `X-Internal-Token`, `X-Source-Service: payment-service`, `X-Tenant-Id`, `X-Actor-User-Id: ""`.
- Body: `{"paymentId":"uuid","status":"SUCCEEDED|FAILED|EXPIRED","paidAt":"ISO-8601|null"}`.
- Gửi **sau commit**, mỗi lần trạng thái QR đổi (webhook APPLIED, late-success → EXPIRED, `expire`, scheduler, lazy-expire khi GET).
- Chỉ gửi một lần, không retry. Lỗi chỉ ghi log WARN. Order phải **idempotent** (có thể nhận trùng, nhận sai thứ tự hoặc không nhận được) và tự poll `GET /internal/qr-payments/{id}` để đối soát (`PendingStockRetryScheduler`).
- `ORDER_SERVICE_URL` rỗng thì không gửi, chỉ log WARN.

### 2.3 Public `/api/payments/**` (JWT, kiểm tra session từ xa)

| Endpoint | Quyền | Kết quả |
|---|---|---|
| `GET /api/payments/{id}` | một trong `sales.order.create`, `sales.order.read.all`, `sales.order.read.own` | `PaymentView`, 404 nếu khác tenant |
| `GET /api/payments?orderId=` | như trên | `PaymentView[]`, mới nhất trước. Chỉ đọc, không lazy-expire |
| `POST /api/payments/{id}/mock/confirm` | `sales.order.create` | Chỉ khi `PAYMENT_MOCK_ENABLED=true`, nếu không thì 404 `MOCK_DISABLED`. Đi qua đúng logic webhook, không cần webhook secret |
| `POST /api/payments/{id}/mock/fail` | `sales.order.create` | như trên, trả trạng thái FAILED. Payment không còn PENDING → 409 với mã từ webhook (`PAYMENT_NOT_PENDING`, `QR_EXPIRED`, ...) |
| `POST /api/payments/webhooks/{provider}` | **public** (không JWT) | xem §2.3.1 |

#### 2.3.1 Webhook

- `provider` không phân biệt hoa thường, hiện chỉ có `MOCK_VIETQR`; khác → 404 `UNKNOWN_PROVIDER`.
- Header `X-Signature` = hex(HMAC-SHA256(`PAYMENT_WEBHOOK_SECRET`, raw body)), không phân biệt hoa thường.
- Body: `{"eventId","transactionId","status":"SUCCEEDED|FAILED|EXPIRED","amount","currency","paidAt"}`.
- Response: `{"code","paymentId","status"}`.

Thứ tự xử lý:

1. Sai hoặc thiếu chữ ký, hoặc secret rỗng → 401 `INVALID_SIGNATURE`. **Không ghi DB** (khác af5194d: bản đó lưu notification chưa xác thực, khiến kẻ tấn công có thể chiếm trước `eventId` của event thật).
2. JSON hỏng, thiếu `eventId` hoặc `transactionId`, hoặc dài quá 150 ký tự → 400 `MALFORMED_PAYLOAD`, không ghi DB.
3. Không tìm thấy `transactionId` → notification REJECTED `UNKNOWN_TRANSACTION`, trả 404.
4. Khoá advisory theo order, rồi `FOR UPDATE` dòng payment.
5. Ghi notification bằng `INSERT ... ON CONFLICT (provider_name, provider_event_id) DO NOTHING`. Đã tồn tại → 200 `DUPLICATE_IGNORED`.
6. Payment không còn PENDING → REJECTED `PAYMENT_NOT_PENDING`, trả 200. Nếu event là SUCCEEDED thì log WARN để xử lý tay.
7. Sai amount hoặc currency → REJECTED `AMOUNT_MISMATCH`, 409, payment giữ nguyên.
8. Status không hỗ trợ → REJECTED `UNSUPPORTED_STATUS`, 400.
9. **SUCCEEDED đến muộn** (theo PM-DECISION 6), khi `expires_at <= now()` (`QR_EXPIRED`), order đã đóng (`ORDER_CLOSED`) hoặc order đã được thu (`ALREADY_PAID`):
   - payment → EXPIRED, notification REJECTED kèm lý do, log WARN, trả 200 với `code` là lý do;
   - order được báo EXPIRED.
10. Trường hợp còn lại:
    - SUCCEEDED → `paid_at = now()` của server (không lấy `paidAt` của provider);
    - FAILED hoặc EXPIRED → đặt status tương ứng;
    - notification APPLIED, trả 200 `APPLIED`, báo order.

### 2.4 QR và tiền mặt chạy song song (D10)

- `CashPaymentPersistence.hasPending` coi QR PENDING chưa hết hạn là "đang chờ". Hệ quả:
  - `POST /internal/payments/cash` → 409 `PAYMENT_PENDING`;
  - `close-unpaid` → 409 `PAYMENT_NOT_CLOSABLE`.
- QR mới bị chặn khi cash đang PROCESSING (bước 5 ở §2.1).
- Cả hai đường dùng chung khoá advisory, nên mỗi order chỉ có một bên thắng. Unique index `payments_one_paid_per_order_uq` là lớp chặn cuối.

### 2.5 InventoryGuaranteeClient (D11, khớp T09)

- `POST {INVENTORY_SERVICE_URL}/internal/inventory/reservations/{reservationId}/guarantee`.
- Header: `X-Internal-Token`, `X-Tenant-Id`, `X-Source-Service: payment-service`.
- Body: `{"orderId","operationId"}`. `operationId` là id của thao tác cash, dùng để inventory replay.
- Kết quả: 200 → `true`; 409 → `false` (CASH_REFUSED); **404 → `false`** (reservation không tồn tại là từ chối dứt khoát); mã khác hoặc lỗi I/O → ném exception, nên thao tác cash giữ PROCESSING đúng như hợp đồng port.
- Bean chỉ được tạo khi `ragpos.clients.inventory-url` (env `INVENTORY_SERVICE_URL`) khác rỗng. Không cấu hình thì hành vi cũ giữ nguyên: cash trả `UNAVAILABLE`.
- **T09 cần lưu ý:** `/internal/inventory/reservations/**` phải đi qua filter secret chung, không qua interceptor credential map (§6.1).

### 2.6 Cho T14 (refund)

- Thêm `/internal/refunds/**` vào `ragpos.security.include-paths` trong `application.yaml` (hiện tại: `/api/payments/**,/internal/qr-payments/**`).
- Có thể dùng lại `PaymentView`, `JdbcQrPaymentStore.lockOrder` (cùng khoá) và `PaymentProviderPort` (cần thêm hàm `refund` nếu muốn hoàn tiền qua provider; mock có thể trả SUCCEEDED ngay).
- Outbox **chưa bật** cho payment. T14 bật `ragpos.outbox.enabled=true` cùng `target-url`/`source-service` khi phát `RefundSucceeded`. Bật outbox cũng bật `@EnableScheduling` của ragpos-common; `QrExpiryScheduler` đã có `@EnableScheduling` riêng nên không xung đột.
- `IdempotencyService` được inject qua `ObjectProvider` vì `PaymentOpenApiTests`/`QrPaymentWebTests` loại bỏ DataSource.
- Cột `payments.refunded_amount`, `refund_reserved_amount` và constraint `payments_refund_limit` đã có sẵn.

## 3. Cấu hình `application.yaml` mới

| Key | Env (mặc định) | Ghi chú |
|---|---|---|
| `ragpos.security.enabled` | `true` | |
| `ragpos.security.jwt-secret` | `JWT_SECRET` (**bắt buộc**, ≥32 byte) | thiếu thì service không khởi động |
| `ragpos.security.internal-secret` | `INTERNAL_AUTH_SECRET` (rỗng) | rỗng thì mọi `/internal/qr-payments/**` trả 401 (fail-closed) |
| `ragpos.security.auth-base-url` | `AUTH_SERVICE_URL` (`http://authentication-service:8081`) | kiểm tra session từ xa |
| `ragpos.security.include-paths` | `/api/payments/**,/internal/qr-payments/**` | `/internal/payments/**` nằm ngoài, vẫn dùng Bearer |
| `ragpos.security.public-paths` | `/actuator/**,/error,/api/payments/webhooks/**,/v3/api-docs/**,/swagger-ui/**,/swagger-ui.html` | |
| `ragpos.clients.order-url` | `ORDER_SERVICE_URL` (rỗng) | rỗng thì không đẩy kết quả |
| `ragpos.clients.inventory-url` | `INVENTORY_SERVICE_URL` (rỗng) | rỗng thì không có guarantee client |
| `ragpos.payment.mock-enabled` | `PAYMENT_MOCK_ENABLED` (`false`) | |
| `ragpos.payment.webhook-secret` | `PAYMENT_WEBHOOK_SECRET` (rỗng) | rỗng thì từ chối mọi webhook |
| `ragpos.payment.qr-expiry-minutes` | `PAYMENT_QR_EXPIRY_MINUTES` (`10`) | nhỏ hơn hold 15 phút |
| `ragpos.payment.qr-expiry.enabled` / `interval-ms` | `PAYMENT_QR_EXPIRY_ENABLED` (`true`) / `PAYMENT_QR_EXPIRY_INTERVAL_MS` (`30000`) | test tắt |

## 4. Needs from T17

1. **compose\*.yaml, payment-service:**
   - thêm `JWT_SECRET`, `JWT_ISSUER` (nếu có), `INTERNAL_AUTH_SECRET`, `AUTH_SERVICE_URL=http://authentication-service:8081`;
   - `ORDER_SERVICE_URL=http://order-service:8083`, `INVENTORY_SERVICE_URL=http://inventory-service:8082`;
   - `PAYMENT_WEBHOOK_SECRET`, `PAYMENT_MOCK_ENABLED` (demo: `true`), `PAYMENT_QR_EXPIRY_MINUTES` (tùy chọn).
   - **Thiếu `JWT_SECRET` thì payment-service không khởi động được.**
2. **Build:** payment-service đã phụ thuộc ragpos-common, nên Dockerfile hoặc compose phải build từ `services/Dockerfile` (cài ragpos-common trước). Build context riêng hiện tại sẽ lỗi vì không resolve được dependency. CI cũng phải `mvn install` ragpos-common trước.
3. **`.env.example`:** thêm `PAYMENT_WEBHOOK_SECRET`, `PAYMENT_MOCK_ENABLED`, `INTERNAL_AUTH_SECRET` (nếu chưa có).
4. **Gateway:** route `/api/payments/**` sang payment-service:8088, gồm cả `/api/payments/webhooks/**` (public, không bắt cookie). Không route `/internal/**`.
5. **Migration:** không cần.

## 5. Kết quả test

`./mvnw -B test` trong `services/payment-service`: **BUILD SUCCESS, 33 test, 0 lỗi, 16 skip** (PG).

| Bộ test | Số | Kết quả | Nội dung |
|---|---|---|---|
| `InternalPaymentControllerTests` (cũ) | 1 | PASS | |
| `PaymentOpenApiTests` (cũ) | 1 | PASS | `/v3/api-docs` vẫn không có `/internal` |
| `CashPaymentIntegrationTests` (cũ, PG) | 8 | SKIP | cần `PAYMENT_TEST_JDBC_URL` |
| `QrPaymentsTests` (unit) | 7 | PASS | chữ ký đúng → apply và notify; sai/thiếu/body bị sửa → 401, store và notifier không bị gọi; secret rỗng → 401; provider lạ → 404; body hỏng/thiếu eventId → 400; mock tắt → 404 `MOCK_DISABLED`; validate create; payload EMVCo |
| `PaymentHttpClientsTests` (stub HTTP) | 2 | PASS | guarantee 200→true, 409→false, 500→ném lỗi, kiểm header/path/body; notifier đúng path/body/header, lỗi 500, lỗi kết nối hoặc URL rỗng không ném exception |
| `QrPaymentWebTests` (MockMvc + filter thật) | 6 | PASS | webhook public nhưng chữ ký sai → 401, không đụng DB; `/internal/qr-payments` thiếu hoặc sai secret → 401; `/internal/payments/**` vẫn dùng Bearer, nằm ngoài filter; `/api/payments` không JWT → 401, thiếu quyền → 403; mock tắt → 404; thiếu Idempotency-Key → 400 |
| `QrPaymentIntegrationTests` (PG) | 8 | SKIP | idempotent, dùng lại QR, key trùng khác nội dung; QR pending chặn cash và close, sau expire thì cash được; cash pending hoặc order đóng chặn QR; webhook APPLIED một lần, duplicate bỏ qua; chữ ký sai hoặc sai amount không đổi trạng thái; success muộn → `QR_EXPIRED` REJECTED; scheduler; mock confirm/fail; race QR và cash |

**Cần chạy:** `PAYMENT_TEST_JDBC_URL=jdbc:postgresql://localhost:5432/<db>?user=..&password=.. ./mvnw -B test`. Mỗi test tự tạo schema riêng từ `infra/postgres/sql/common/operation_requests.sql` và `06_payment.sql`. Phần SQL PG (advisory lock, `FOR UPDATE SKIP LOCKED`, `ON CONFLICT ... RETURNING`, bind `NULL` UUID) **chưa được chạy thật trên DB**. T18/T19 hoặc PM nên chạy bộ này trước khi merge.

## 6. Vấn đề còn mở

1. **(Quan trọng) Test PG chưa chạy được** (xem §5).
2. Không có cache cho kiểm tra session từ xa: mỗi request `/api/payments` gọi auth một lần (07 §7.2).
3. `sales.order.read.own` xem được mọi payment trong tenant, giống af5194d. Payment không biết ai tạo order.
4. `X-Actor-User-Id` gửi sang order/inventory là chuỗi rỗng (payment không có actor cho callback). Filter của ragpos-common chấp nhận giá trị rỗng.
5. Khi tạo QR mới, QR quá hạn được đặt EXPIRED nhưng **không** báo order (order đang chủ động tạo QR mới nên đã biết). Scheduler và GET vẫn báo trong các trường hợp khác.
6. `OpenApiConfig` vẫn mô tả "Thanh toán hiện chỉ có endpoint nội bộ.", nay đã lỗi thời. Không sửa vì nằm ngoài danh sách file được phép sửa. Đổi 1 dòng nếu PM đồng ý.
7. Khác af5194d: QR đang mở mà khác số tiền → 409 `QR_PAYMENT_PENDING` thay vì tự expire QR cũ, để tránh khách trả QR cũ rồi bị REJECTED. Order phải `expire` trước khi tạo QR với số tiền mới.
8. `paid_at` lấy giờ server khi nhận webhook, không lấy `paidAt` của provider.

## Kiểm chứng của điều phối (Claude Opus, 2026-12-16)
- Chạy test Postgres trên PostgreSQL 16.11 tạm: **33/33 PASS, 0 skip**, gồm 8 test cash cũ và 8 test QR mới. Vậy toàn bộ SQL mới (advisory lock, SKIP LOCKED, ON CONFLICT) đã chạy trên DB thật.
- Đã sửa mô tả lỗi thời trong `OpenApiConfig` (1 dòng).
- Các quyết định executor tự đưa ra (guarantee 404 → false; không lưu webhook có chữ ký sai; QR đang mở khác số tiền → 409; `paid_at` theo giờ server): Claude điều phối **chấp nhận**. Lý do: đều an toàn hơn hoặc tương đương af5194d, không cần PM.
