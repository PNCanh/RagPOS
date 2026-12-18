# Handoff 12 (T12): order-service, thanh toán QR, callback payment-result, scheduler phục hồi

- **Trạng thái:** HOÀN THÀNH về code và test. Executor trước bị cắt trước khi viết handoff; file này do agent khác viết lại bằng cách đọc mã (không sửa code). Chưa commit. Điều phối kiểm chứng ngày 2026-12-17: `services/order-service ./mvnw -B -q test` với `SALES_TEST_JDBC_URL='jdbc:postgresql://127.0.0.1:55432/postgres?user=postgres'` (PG 16 tạm) cho **79 test, 0 lỗi, 0 skip** (trước khi T15 thêm 4 test; sau T15: 83/83 PASS) (trong đó `QrCheckoutIntegrationTests` 12, `QrCheckoutWebTests` 4). Không đặt biến thì các test PG skip, phần còn lại PASS.
- **Phạm vi:** chỉ `services/order-service/**`. Không sửa `ManageOrderLifecycle`, `CompleteCashOrder`, `CashCheckoutPersistence`, `FindOrder` (D: 06 §3). File trả hàng (T15: `ReturnController`, `InternalReturnController`, `ManageReturns`, `ReturnPersistence`, `RefundHttpClient`, `ReturnRefundRetryScheduler`) nằm ngoài handoff này.
- **Căn cứ:** 06 §1 D10, D11, §2 bước 5-7, §3 (T12), §4 (T12), §6 (secret dùng chung, REJECTED khi QR muộn); 13 (hợp đồng payment); 11 (mẫu `payment-state`, client, cấu hình).

## 1. File

| File (dưới `services/order-service/src`) | Loại | Ghi chú |
|---|---|---|
| `main/resources/application.yaml` | sửa (commit 44ebf05) | `ragpos.security.include-paths` thêm `/api/orders/*/payments/qr`, `/api/orders/*/payments/qr/**`, `/api/orders/*/payment-status` (cùng `/api/returns*`, `/internal/returns/**` của T15) |
| `adapter/in/web/QrCheckoutController` | mới | `POST /api/orders/{id}/payments/qr`, `GET .../payment-status`, `POST .../payments/qr/cancel` |
| `adapter/in/web/PaymentResultController` | mới | `POST /internal/orders/{id}/payment-result` (callback từ payment) |
| `application/command/QrCheckout` | mới | điều phối QR; port `Payments`, `ReservationGuard`, `Store` |
| `adapter/out/persistence/QrCheckoutPersistence` | mới | `QrCheckout.Store` bằng `JdbcClient`, `operation_requests` loại `QR_CHECKOUT` |
| `adapter/out/client/QrPaymentHttpClient` | mới | cài `QrCheckout.Payments` (payment `/internal/qr-payments`) |
| `adapter/out/client/QrReservationGuardHttpClient` | mới | cài `QrCheckout.ReservationGuard` (inventory `.../guarantee`) |
| `adapter/in/scheduler/PendingStockRetryScheduler` | mới | phục hồi PAID_PENDING_STOCK và poll QR mất callback |
| `test/.../QrCheckoutIntegrationTests` (PG), `adapter/in/web/QrCheckoutWebTests` | mới (test) | mục 6 |

Không thêm migration. Dùng lại `operation_requests`, `orders.payment_id/paid_at/status`, `order_history`, `CompleteCashOrder.Store.complete` (ghi `OrderCompleted` đúng một lần) và `ManageOrderLifecycle.Inventory.issue` (T11). `QrCheckout` lấy `Inventory`, `ReservationGuard`, `Payments` qua `ObjectProvider`, nên thiếu URL thì service vẫn khởi động.

## 2. Hợp đồng API

Lỗi nghiệp vụ trả theo `ApiErrorResponse` của ragpos-common (`errorCode`). Xác thực ragpos-common (JWT + `verify-session` từ xa) cho 3 endpoint public; shared secret cho callback.

### 2.1 Public (JWT)

| Endpoint | Quyền | Kết quả |
|---|---|---|
| `POST /api/orders/{orderId}/payments/qr` | `sales.order.create` | Header `Idempotency-Key` **bắt buộc** (tối đa 128 ký tự, không NUL) nếu không 400 `IDEMPOTENCY_KEY_REQUIRED`. **201** `{orderId, paymentId, qrPayload, expiresAt, status, amount, currency}` (luôn 201, kể cả replay hoặc QR còn sống). Chỉ người tạo đơn (`created_by`); người khác hoặc tenant khác 404 `ORDER_NOT_FOUND` |
| `GET /api/orders/{orderId}/payment-status` | một trong `sales.order.create`, `sales.order.read.own`, `sales.order.read.all` | 200 `{orderId, orderStatus, paymentId, status, expiresAt, qrPayload}`. Có `read.all` thì xem được đơn người khác, còn lại chỉ đơn của mình; không thấy thì 404. `status`: `NONE` (chưa có QR), `PENDING`, `SUCCEEDED`, `FAILED`, hoặc trạng thái payment (`EXPIRED`...). **Poll payment** nếu attempt đang PROCESSING hoặc đơn đang PAID_PENDING_STOCK và áp kết quả (dự phòng khi mất callback) |
| `POST /api/orders/{orderId}/payments/qr/cancel` | `sales.order.create` | Hủy QR đang chờ: gọi payment `expire`, đóng attempt. 200 như `payment-status`. Chỉ người tạo đơn. Không có QR 404 `QR_PAYMENT_NOT_FOUND`; QR đang được tạo (chưa có paymentId) 409 `QR_PAYMENT_IN_PROGRESS`; khách đã trả 409 `PAYMENT_ALREADY_COLLECTED` (đơn vẫn đi tiếp tới COMPLETED). Attempt đã đóng thì trả trạng thái hiện tại (idempotent) |

Mã lỗi của `create`:

| Mã | HTTP | Khi nào |
|---|---|---|
| `ORDER_NOT_FOUND` | 404 | không thấy đơn hoặc không phải người tạo |
| `ORDER_NOT_PAYABLE` | 409 | đơn không ở `AWAITING_PAYMENT` hoặc đã có `payment_id` |
| `ORDER_NOT_RESERVED` | 409 | đơn chưa có `reservation_id` |
| `CASH_CHECKOUT_PENDING` | 409 | có op `CASH_CHECKOUT` đang `PROCESSING` hoặc `NEEDS_RECONCILIATION` (yêu cầu T12 trong 06 §4) |
| `QR_PAYMENT_PENDING` | 409 | QR cũ đã quá `expires_at` ở order nhưng payment vẫn báo PENDING (attempt STALE); hoặc payment trả `QR_PAYMENT_PENDING` |
| `PAYMENT_ALREADY_COLLECTED` | 409 | QR cũ đã thành công khi re-check |
| `QR_PAYMENT_REFUSED` | 409 | replay một yêu cầu đã bị từ chối trước khi có QR; hoặc payment từ chối không kèm mã (nếu payment trả mã, mã đó được chuyển tiếp, ví dụ `CASH_PAYMENT_PENDING`, `ORDER_CLOSED`, `PAYMENT_ALREADY_COLLECTED`) |
| `RESERVATION_NOT_ACTIVE` | 409 | inventory `guarantee` trả 409 hoặc 404 (hold hết hạn, đã giải phóng): cần hủy đơn và tạo lại |
| `INVENTORY_UNAVAILABLE` / `PAYMENT_SERVICE_UNAVAILABLE` | 503 | inventory hoặc payment lỗi, timeout, body sai |
| `QR_INTEGRATION_UNAVAILABLE` | 503 | chưa cấu hình URL payment hoặc inventory |
| `IDEMPOTENCY_KEY_REQUIRED` | 400 | thiếu hoặc sai khóa |

401 thiếu JWT hoặc session bị thu hồi; 403 thiếu quyền.

### 2.2 Nội bộ: callback từ payment

`POST /internal/orders/{orderId}/payment-result`, header `X-Internal-Token: ${INTERNAL_AUTH_SECRET}` + `X-Tenant-Id` (ragpos-common; include-path `/internal/orders/**` đã có). Thiếu hoặc sai secret 401; thiếu tenant 403. Không hiện trong OpenAPI (`paths-to-exclude: /internal/**`, có test).

- Body `{"paymentId":"uuid","status":"SUCCEEDED|FAILED|EXPIRED|PENDING","paidAt":"ISO|null"}` (đúng như 13 §2.2). Thiếu `paymentId` hoặc `status` 400 `VALIDATION_ERROR`; status khác 400 `UNSUPPORTED_STATUS`.
- Response 200 `{orderId, paymentId, outcome}`, `outcome` thuộc: `COMPLETED`, `PAID_PENDING_STOCK`, `FAILED`, `PENDING`, `IGNORED`, `NEEDS_RECONCILIATION`.
- **Idempotent, chịu trùng và sai thứ tự**; `paymentId` không thuộc attempt nào của đơn thì `IGNORED` (200, chỉ log WARN). Nếu callback đến trước khi order ghi kết quả create thì gán paymentId vào attempt `PROCESSING` chưa liên kết duy nhất.

### 2.3 Client gọi đi

**Payment** (`QrPaymentHttpClient`, theo 13 §2.1), `InternalRestClientFactory.forBaseUrl(url)` gửi `X-Internal-Token`, `X-Source-Service: order-service`, kèm `X-Tenant-Id` và `X-Actor-User-Id` mỗi request:

| Port | Gọi | Ghi chú |
|---|---|---|
| `create` | `POST /internal/qr-payments`, `Idempotency-Key = operation_id` của attempt, body `{orderId, reservationId, amount, currency, actorId}` | amount/currency lấy từ `orders.total_amount/currency` |
| `get` | `GET /internal/qr-payments/{id}` | payment tự đặt EXPIRED nếu quá hạn |
| `expire` | `POST /internal/qr-payments/{id}/expire` | idempotent với EXPIRED/FAILED; 409 `PAYMENT_NOT_PENDING` thì order đọc lại bằng `get` |

4xx -> `Refused(errorCode)`; 5xx, timeout, body thiếu `paymentId/status` -> 503 `PAYMENT_SERVICE_UNAVAILABLE`. Bean chỉ tạo khi `order.qr.payment-url` hoặc `PAYMENT_SERVICE_URL` khác rỗng.

**Inventory guarantee** (`QrReservationGuardHttpClient`, khớp 13 §2.5): `POST {order.clients.inventory-url}/internal/inventory/reservations/{rid}/guarantee`, body `{orderId, operationId}` (operationId = id attempt), header `X-Tenant-Id` + secret. 200 -> true; **409 hoặc 404 -> false**; mã khác hoặc I/O -> `Unavailable`. Gọi **trước** khi tạo QR, nên hold không bị scheduler của inventory giải phóng khi khách đang trả.

**Inventory issue** (đã có từ T11 `InventoryHttpClient.issue`): `POST .../{rid}/commit` với `operationId` = id attempt QR, trả `stockOperationId`; dùng lại để idempotent.

## 3. Trạng thái và chuyển đổi

Mỗi lần mở QR là một dòng `operation_requests(operation_type='QR_CHECKOUT')`, `request_key = <orderId>` (lần 1) hoặc `<orderId>:<n>`, `request_hash` = SHA-256 của Idempotency-Key, `actor_user_id` = người tạo. `result_data = {payment_id, expires_at}` sau khi payment tạo QR (đúng quy tắc `payment-state` của T11), thêm `payment_status` khi FAILED.

| Op `status` | Ý nghĩa | `payment-state` |
|---|---|---|
| `PROCESSING` | QR đang chờ trả (hoặc đang được tạo) | `PENDING` (trừ khi `expires_at` đã qua) |
| `SUCCEEDED` | đã thu, đơn sang PAID_PENDING_STOCK | `SUCCEEDED` |
| `FAILED` | payment FAILED/EXPIRED, hủy, hoặc không tạo được (`payment_status = NOT_CREATED`) | `NONE` |
| `NEEDS_RECONCILIATION` | thu thành công nhưng đơn không nhận được (muộn) | `NONE` (không tính PENDING/SUCCEEDED) |

`begin` (một transaction, `SELECT ... FOR UPDATE` đơn, cùng khóa với cash) quyết định:
- có attempt `PROCESSING`: nếu đã có payment và `expires_at` qua thì `STALE` (poll payment rồi mở mới nếu FAILED/EXPIRED; còn PENDING thì 409), ngược lại `LIVE` (trả lại đúng QR đó, bất kể Idempotency-Key mới);
- không có `PROCESSING` mà có attempt cùng key hash: `REPLAY` (trả QR cũ, hoặc `QR_PAYMENT_REFUSED` nếu chưa từng có payment);
- còn lại: kiểm đơn `AWAITING_PAYMENT`, không `payment_id`, có `reservation_id`, không có cash in-flight (409 `CASH_CHECKOUT_PENDING`), rồi tạo attempt `NEW`.

Luồng thành công (callback, poll hoặc scheduler cùng đi qua `apply`):
1. `SUCCEEDED` -> `recordPaid` (khóa đơn): đơn `AWAITING_PAYMENT` -> `PAID_PENDING_STOCK`, ghi `payment_id`, `paid_at`, history `QR_PAYMENT_CONFIRMED` (`source_service=payment-service`), op `SUCCEEDED`.
2. `Inventory.issue` (commit hold, IK = op id) rồi `CompleteCashOrder.Store.complete` -> `COMPLETED` và outbox `OrderCompleted` **một lần**. Gọi lặp: `recordPaid` thấy `payment_id` trùng nên không đổi đơn lần nữa; `complete` không ghi thêm vì đơn không còn ở PAID_PENDING_STOCK. Test có 2 callback tuần tự và nhiều callback song song, đều đúng 1 `OrderCompleted`.
3. Nếu inventory lỗi (`Unavailable` hoặc `Conflict`) thì đơn **giữ PAID_PENDING_STOCK** và `outcome=PAID_PENDING_STOCK`; scheduler thử lại.

Các trường hợp khác:
- `FAILED`/`EXPIRED`: op -> `FAILED`, đơn giữ `AWAITING_PAYMENT`, mở QR mới được (key mới). Chỉ tác động op đang `PROCESSING`, nên callback FAILED muộn không phá op đã `SUCCEEDED`.
- **409 khi cash đang PROCESSING**: `create` trả `CASH_CHECKOUT_PENDING` (check ở order, dựa op `CASH_CHECKOUT` cùng khóa đơn); phía payment cũng chặn (`CASH_PAYMENT_PENDING`), và QR PENDING chặn cash ở payment (`PAYMENT_PENDING`, D10). Phía order cash (`CashCheckoutPersistence`) **không** được sửa và không biết QR; chặn nhờ payment.
- **QR thành công muộn (PM 6 -> `REJECTED`)**: nếu khi `recordPaid` đơn không còn `AWAITING_PAYMENT` (đã hủy, hết hạn hold) hoặc đã có `payment_id` khác hoặc mất `reservation_id` thì op -> `NEEDS_RECONCILIATION`, đơn **không đổi**, `outcome=NEEDS_RECONCILIATION`, log WARN, xử lý tay (hoàn tiền). Payment cũng đã đánh dấu thông báo REJECTED với các trường hợp `QR_EXPIRED`/`ORDER_CLOSED`/`ALREADY_PAID` (13 §2.3.1 bước 9), nên order thường nhận `EXPIRED` chứ không phải `SUCCEEDED`; nhánh `NEEDS_RECONCILIATION` là lớp chặn cuối ở order. Test: `lateSuccessOnACancelledOrderNeedsReconciliation`.

## 4. Scheduler (`PendingStockRetryScheduler`)

- **Mặc định TẮT**: `@ConditionalOnProperty order.qr.retry.enabled=true` (không có khối trong `application.yaml`). Bật bằng env `ORDER_QR_RETRY_ENABLED=true` (relaxed binding). Có `@EnableScheduling` riêng.
- Mỗi `order.qr.retry.interval-ms` (mặc định 30000, cũng là initial delay), mỗi lượt hai việc, quét **mọi tenant**, lỗi từng dòng chỉ log WARN:
  1. `stuckPendingStock(batch-size=50)`: đơn `PAID_PENDING_STOCK` có attempt QR `SUCCEEDED` khớp `payment_id` (sắp theo `updated_at`) -> `retryPendingStock` (issue + complete).
  2. `unsettled(idle-seconds=60, batch-size=50)`: attempt QR `PROCESSING` có `payment_id` và `updated_at` cũ hơn 60 giây -> `reconcile` (GET payment rồi `apply`). Trạng thái `PENDING` thì `touch` để xoay vòng.
- Thuộc tính: `order.qr.retry.enabled`, `.interval-ms`, `.batch-size`, `.idle-seconds`.
- Đơn chỉ do cash không bị quét (điều kiện có op QR `SUCCEEDED`).

## 5. Cấu hình

| Key | Env (mặc định) | Ghi chú |
|---|---|---|
| `order.qr.payment-url` | `PAYMENT_SERVICE_URL` (rỗng) | không có thì không có bean `QrPaymentHttpClient`; `create/status/cancel` trả 503 `QR_INTEGRATION_UNAVAILABLE`. **Cùng env với client cash cũ** `PaymentHttpClient` (cái đó còn cần `PAYMENT_INTERNAL_TOKEN`) và `RefundHttpClient` của T15 |
| `order.clients.inventory-url` | `INVENTORY_SERVICE_URL` (rỗng) | dùng cho `QrReservationGuardHttpClient` và `InventoryHttpClient` (T11) |
| `ragpos.security.internal-secret` | `INTERNAL_AUTH_SECRET` | dùng cho `/internal/orders/**` và mọi client nội bộ (QR payment, guarantee) |
| `ragpos.security.include-paths` | (cố định trong yaml) | đã có 3 path public QR; thiếu thì endpoint trả 401 (fail-closed) |
| `order.qr.retry.enabled` / `.interval-ms` / `.batch-size` / `.idle-seconds` | chưa có env tường minh (`ORDER_QR_RETRY_ENABLED` hoạt động nhờ relaxed binding) | `false` / `30000` / `50` / `60` |

## 6. Kết quả test

`QrCheckoutWebTests` (4, filter thật, không DB) và `QrCheckoutIntegrationTests` (12, PG, stub HTTP cho payment/inventory):

| Test | Nội dung |
|---|---|
| Web | create cần JWT và `sales.order.create`; status/cancel cần quyền tương ứng; callback cần secret + tenant (401/403); OpenAPI có endpoint QR, không có callback |
| createsQrAfterGuaranteeing... | guarantee trước, rồi tạo QR; header secret/tenant/IK; op `QR_CHECKOUT` ghi `payment_id` + `expires_at`; `payment-state` PENDING |
| qrIsRefusedWhileACashCheckoutIsProcessing | `CASH_CHECKOUT_PENDING` 409 |
| qrNeedsAnOrderAwaitingPaymentAndAnActiveHold | `ORDER_NOT_PAYABLE`, hold không còn ACTIVE (guarantee 409/404) |
| succeededCallbackCompletesTheOrderOnce... | callback trùng: 1 `OrderCompleted` |
| concurrentDuplicateCallbacksWriteOneCompletion | song song: 1 completion |
| failedCallbackClosesTheAttempt... | FAILED -> `payment-state` NONE, mở QR mới được |
| unknownPaymentResultIsIgnored | `IGNORED` |
| schedulerRecoversAnOrderStuckInPaidPendingStock | issue lỗi lần đầu rồi hoàn tất |
| schedulerPollsPaymentWhenTheCallbackWasLost | poll payment, hoàn tất |
| paymentStatusPollDrivesCompletion | GET `payment-status` hoàn tất đơn |
| cancelExpiresTheQrAndFreesTheOrder | cancel -> payment `expire`, đơn mở lại |
| lateSuccessOnACancelledOrderNeedsReconciliation | op `NEEDS_RECONCILIATION`, đơn giữ nguyên |

Toàn bộ order-service: 79 test PASS (83 sau T15) (có PG), 0 skip. Lệnh: `services/order-service: SALES_TEST_JDBC_URL='jdbc:postgresql://127.0.0.1:55432/postgres?user=postgres' ./mvnw -B -q test`.

## 7. Needs from T17

1. **compose\*.yaml, order-service** (build từ `services/Dockerfile`, như handoff 11). Cho QR cần thêm/bảo đảm:
   - `PAYMENT_SERVICE_URL=http://payment-service:8088` (QR + cash + refund dùng chung); cash cũ còn cần `PAYMENT_INTERNAL_TOKEN` (cùng giá trị với payment);
   - `INVENTORY_SERVICE_URL=http://inventory-service:8082` (guarantee + issue);
   - `INTERNAL_AUTH_SECRET` (cùng giá trị mọi service), `JWT_SECRET` (bắt buộc), `JWT_ISSUER` (tuỳ chọn), `AUTHENTICATION_SERVICE_URL=http://authentication-service:8081`;
   - `ORDER_QR_RETRY_ENABLED=true` (**bắt buộc bật** nếu muốn phục hồi PAID_PENDING_STOCK và mất callback; mặc định tắt); tuỳ chọn `ORDER_QR_RETRY_INTERVAL_MS` (30000), `ORDER_QR_RETRY_BATCH_SIZE` (50), `ORDER_QR_RETRY_IDLE_SECONDS` (60);
   - giữ `ORDER_OUTBOX_ENABLED=true` + `REPORT_EVENTS_URL=http://report-service:8085/internal/events` để `OrderCompleted` của đơn QR tới report.
2. **payment-service:** `ORDER_SERVICE_URL=http://order-service:8083` (callback `payment-result`), `INTERNAL_AUTH_SECRET` cùng giá trị, `INVENTORY_SERVICE_URL` (guarantee của cash), `PAYMENT_WEBHOOK_SECRET`, `PAYMENT_MOCK_ENABLED=true` cho demo/E2E, `PAYMENT_QR_EXPIRY_MINUTES` (mặc định 10, phải < hold 15 phút).
3. **inventory-service:** `ORDER_SERVICE_URL=http://order-service:8083` cho `payment-state`; `RESERVATION_HOLD_MINUTES=15`; `ragpos.outbox.enabled=false`; `/internal/inventory/reservations/**` do filter secret chung bảo vệ (06 §6.1).
4. **Gateway:** route `/api/orders/**` (đã có) bao phủ `payments/qr`, `payments/qr/cancel`, `payment-status`; **không** route `/internal/**`.
5. **Không cần migration.** Quyền dùng sẵn: `sales.order.create`, `sales.order.read.own`, `sales.order.read.all`.
6. **E2E (T18):** cần thứ tự `confirm -> POST /api/orders/{id}/payments/qr -> POST /api/payments/{pid}/mock/confirm -> callback -> GET payment-status = SUCCEEDED, order COMPLETED`; cần `PAYMENT_MOCK_ENABLED=true`.

## 8. Vấn đề còn mở / rủi ro cho T19

1. **Guarantee là vĩnh viễn:** `guarantee` được gọi mỗi lần mở QR (kể cả QR sau đó FAILED/EXPIRED/hủy). Theo D11, scheduler hết hạn của inventory bỏ qua reservation đã guaranteed, nên đơn `AWAITING_PAYMENT` có QR đã chết sẽ giữ hàng cho tới khi bị hủy tay (release) và không tự hết hạn sau 15 phút. Cần xác nhận với thiết kế/PM hoặc dọn đơn treo.
2. **`recordPaid` không kiểm trạng thái op:** nếu có callback `SUCCEEDED` cho attempt đã `FAILED` (ví dụ đã nhận `EXPIRED`) mà đơn vẫn `AWAITING_PAYMENT` thì đơn vẫn bị chuyển PAID. An toàn chừng nào payment không bao giờ báo SUCCEEDED sau EXPIRED (13 §2.3.1 bước 9 bảo đảm). Nên review kỹ vì order tin payment hoàn toàn.
3. **Kẹt PAID_PENDING_STOCK vô hạn:** `issue` trả `Conflict` (reservation không ACTIVE) cũng bị coi như tạm thời, scheduler thử lại mãi mỗi 30 giây, chỉ log WARN. Nếu bật scheduler thì không tự thoát; nếu không bật scheduler, chỉ `GET payment-status` kích hoạt lại.
4. **Scheduler mặc định tắt và không có khối trong yaml:** quên `ORDER_QR_RETRY_ENABLED` thì mất phục hồi sau khi mất callback (payment gửi callback một lần, không retry).
5. **`apply` ném 400 `UNSUPPORTED_STATUS`** khi payment ở trạng thái `REFUND_PENDING`/`REFUNDED`: `GET payment-status` và `reconcile` của đơn đã thu rồi hoàn tiền sẽ lỗi 400/exception (scheduler chỉ quét attempt `PROCESSING` nên khó xảy ra, `payment-status` thì có thể).
6. **Hủy đơn khi QR đang PENDING:** order không tự `expire` QR; phụ thuộc payment chặn `closeUnpaid` (409 khi QR PENDING, D10). Client phải gọi `payments/qr/cancel` trước khi hủy đơn.
7. **`cancel` chỉ cho người tạo đơn** (kể cả người có `read.all`); `status` thì cho `read.all`. Cố ý hay chưa, cần PM xác nhận.
8. **Hai khóa:** order dùng `SELECT ... FOR UPDATE` trên `orders`, payment dùng advisory lock theo `tenant:order`; hai khóa khác nhau nên chặn chéo chủ yếu dựa các kiểm tra trạng thái ở hai phía, không phải khóa chung. Race "cash bắt đầu trong khoảng giữa `begin` commit và payment tạo QR" được payment chặn (`hasPending` D10), và order trả 409 cho cash; nên T19 xem lại.
9. **Không có retry bên trong** các client (`QrPaymentHttpClient`, guard); lỗi giữa chừng để lại attempt `PROCESSING` chưa có `payment_id`; `create` lại (cùng hoặc khác key) sẽ drive lại cùng attempt (idempotent nhờ IK = operation id ở payment), `cancel` trả 409 `QR_PAYMENT_IN_PROGRESS` cho tới lúc đó. Attempt `PROCESSING` chưa có paymentId không có TTL và không nằm trong scan `unsettled` (chỉ quét attempt có `payment_id`).
10. **Callback chỉ log khi `IGNORED`** (kể cả tenant/đơn không tồn tại, vẫn trả 200); không có metric/cảnh báo cho `NEEDS_RECONCILIATION`; xử lý tay hoàn toàn thủ công (chưa có endpoint).
11. Hai cơ chế xác thực song song như handoff 11 (đường cũ `/api/auth/me`, đường mới JWT + `verify-session`), mỗi request mới gọi auth một lần.
12. `PaymentResultController` và `QrCheckoutController` là package-private (không public), phù hợp mẫu hiện có; `PendingStockRetryScheduler` là `public` còn `ReturnRefundRetryScheduler` (T15) thì không: chỉ là khác biệt phong cách.
