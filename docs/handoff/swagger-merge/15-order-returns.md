# Handoff 15 (T15): order-service, trả hàng (FR-POS11)

- **Trạng thái:** HOÀN THÀNH. `./mvnw -B test` PASS cả khi có và không có Postgres. Với PG tạm (`SALES_TEST_JDBC_URL`): 83 test, 0 lỗi, 0 skip. Không có PG: 83 test, 51 skip, 0 lỗi.
- **Người thực hiện:** Claude Opus (executor thứ nhất viết mã, bị ngắt trước khi viết test PG và handoff; executor thứ hai review, viết `ReturnsIntegrationTests`, sửa 1 lỗi, viết file này). Nhánh `merge/conflict-pr11-pr15`. Chưa commit.
- **Phạm vi:** chỉ file T15 trong `services/order-service/**` và file này. Không sửa `ManageOrderLifecycle`, `CompleteCashOrder`, `CashCheckoutPersistence`, `FindOrder`, file T12 (QR) hay `pom.xml`/`application.yaml` (include-paths `/api/returns`, `/api/returns/**`, `/internal/returns/**` đã có từ commit 44ebf05).
- **Căn cứ:** 06 §1 D6, D7, §2 bước 9–10, §3 (T15), §4 dòng T15, §6 (secret chung `X-Internal-Token` / `INTERNAL_AUTH_SECRET`, không `@InternalCaller`); 10 §4 (hợp đồng inventory), 14 (refund payment), 11 (mẫu client/test).

## 1. File

| File | Loại | Ghi chú |
|---|---|---|
| `application/command/ManageReturns` | mới | lệnh create/approve/reject/retryRefund/refundResult/stockReceived; port `Store`, `Refunds`; quy tắc tiền `refundFor` (D6) và trạng thái `settle` |
| `application/query/ReturnView` | mới | view trả hàng + dòng; `Page` cho danh sách; `refundErrorCode` chỉ có khi payment từ chối |
| `adapter/out/persistence/ReturnPersistence` | mới | JdbcClient trên `return_requests`/`return_items`, khoá đơn rồi dòng đơn rồi phiếu trả; ghi `order_history`; đồng bộ trạng thái đơn |
| `adapter/out/client/RefundHttpClient` | mới | cài `ManageReturns.Refunds`: `POST payment /internal/refunds` |
| `adapter/in/web/ReturnController` | mới | `/api/returns/**` |
| `adapter/in/web/InternalReturnController` | mới | `/internal/returns/{id}`, `/stock-received`, `/refund-result` |
| `adapter/in/scheduler/ReturnRefundRetryScheduler` | mới | gửi lại refund PENDING (mặc định tắt) |
| Test `adapter/in/web/ReturnAuthWebTests` | mới | filter thật + quyền, không DB |
| Test `ReturnsIntegrationTests` | mới | PG thật, `RefundHttpClient` thật trỏ tới stub payment |

Bảng `return_requests`, `return_items`, `order_history` đã có trong `infra/postgres/sql/05_sales.sql`. Không thêm migration.

## 2. Hợp đồng

### 2.1 API công khai `/api/returns` (ragpos-common: JWT + kiểm tra session từ xa)
Lỗi dạng `ApiErrorResponse` `{status, errorCode, message, fieldErrors, timestamp}`. Không token → 401; thiếu quyền → 403 `PERMISSION_DENIED`.

| Endpoint | Quyền | Kết quả |
|---|---|---|
| `POST /api/returns` (header `Idempotency-Key` bắt buộc, ≤128) body `{orderId, reason, lines:[{orderItemId, quantity}]}` (`items` cũng nhận) | `sales.return.create` | 201 `ReturnView` (status `REQUESTED`, `refundAmount` = ước tính) |
| `GET /api/returns?orderId=&status=&page=&size=` | một trong `sales.return.create`, `sales.return.approve`, `inventory.return.receive` | 200 `{items, page, size, totalElements, totalPages}`, mới nhất trước, size mặc định 20, tối đa 100 |
| `GET /api/returns/{id}` | như trên | 200 `ReturnView`; 404 `RETURN_NOT_FOUND` |
| `POST /api/returns/{id}/approve` body tuỳ chọn `{lines:[{orderItemId, quantity}], note}` (bỏ `lines` = duyệt đúng số yêu cầu; dòng không có trong override duyệt 0) | `sales.return.approve` | 200 `ReturnView`; gọi payment ngay sau commit |
| `POST /api/returns/{id}/reject` body `{reason}` | `sales.return.approve` | 200, status `REJECTED`, đơn giữ nguyên trạng thái |
| `POST /api/returns/{id}/refund/retry` | `sales.return.approve` | 200; gửi lại refund PENDING/FAILED với cùng key/body; đã SUCCEEDED hoặc NONE thì trả nguyên |

Mã lỗi chính:
- 400: `IDEMPOTENCY_KEY_REQUIRED`, `ORDER_REQUIRED`, `RETURN_REASON_REQUIRED`, `RETURN_LINES_REQUIRED`, `TOO_MANY_LINES` (>200), `RETURN_ITEM_REQUIRED`, `RETURN_ITEM_DUPLICATED`, `INVALID_QUANTITY` (≤0, hoặc lẻ hơn `quantity_scale` của sản phẩm, không làm tròn), `RETURN_ITEM_NOT_IN_ORDER`, `APPROVED_EXCEEDS_REQUESTED`, `RETURN_NOTHING_APPROVED`, `REJECT_REASON_REQUIRED`, `TEXT_TOO_LONG` (>1000), `INVALID_RETURN_STATUS`.
- 404: `ORDER_NOT_FOUND` (kể cả đơn của tenant khác), `RETURN_NOT_FOUND`.
- 409: `ORDER_NOT_RETURNABLE` (đơn không ở `COMPLETED`/`RETURN_PROCESSING`/`PARTIALLY_RETURNED`), **`RETURN_EXCEEDS_SOLD`** (`fieldErrors[orderItemId]` = "còn có thể trả N"), `RETURN_ALREADY_DECIDED`, `REFUND_NOT_RETRYABLE`, `IDEMPOTENCY_KEY_REUSED` (cùng key khác body, từ `IdempotencyService`).

**Tổng cộng dồn:** số còn trả được của một dòng = số bán − (yêu cầu `REQUESTED` khác tính theo `requested_quantity`) − (yêu cầu đã duyệt tính theo `approved_quantity`); yêu cầu `REJECTED` không tính. Kiểm tra lại lúc duyệt. Các dòng đơn bị `FOR UPDATE` nên hai yêu cầu song song của cùng đơn chạy tuần tự.

**Tiền hoàn (D6):** mỗi dòng `line_total × qty_duyệt / qty_bán` (HALF_UP, 2 chữ số, qua `MoneyMath.prorate`). Lần duyệt làm tổng số đã duyệt của dòng chạm số bán lấy phần còn lại `line_total − tổng đã duyệt trước` để tổng khớp tuyệt đối. Ví dụ dòng 3 cái = 100.00: 33.33 + 33.33 + 33.34. Chiết khấu dòng đã nằm trong `line_total_amount`; `orders.discount_amount` là tổng chiết khấu dòng nên không cần chia thêm.

### 2.2 Gọi payment: `POST {payment}/internal/refunds` (khớp 14)
- Header: `X-Internal-Token` (secret chung), `X-Source-Service: order-service`, `X-Tenant-Id`, `X-Actor-User-Id` = người duyệt (lưu ở `approved_by`, nên retry ra cùng hash), **`Idempotency-Key: return:{returnId}`**.
- Body: `{paymentId, orderId, returnId, amount, currency, reason, items:[{orderItemId, returnItemId, productId, returnedQuantity, allocatedAmount}]}`; dòng có số duyệt hoặc tiền bằng 0 không gửi. Body dựng lại từ DB mỗi lần gửi.
- Approve commit trước (refund `PENDING`), rồi gọi payment **ngoài transaction**:
  - 2xx có `refundId` + `status` → ghi `refund_id`, `refund_status` = status (SUCCEEDED/FAILED/PENDING; giá trị lạ coi là PENDING).
  - 400/404/409/422 có `errorCode` → `refund_status=FAILED`, response approve/retry có `refundErrorCode`. Có thể retry (payment không lưu lần bị từ chối, D7).
  - 5xx, 401/403, timeout, body lỗi → giữ `PENDING`, `refund_id` null; chờ retry (endpoint hoặc scheduler).
- Tổng tiền hoàn bằng 0 → `refund_status=NONE`, không gọi payment.

### 2.3 API nội bộ `/internal/returns/{returnId}` (secret chung `X-Internal-Token` + `X-Tenant-Id`)
Thiếu/sai secret → 401, thiếu tenant → 403 (ragpos-common). JWT người dùng không vào được. Không có trong OpenAPI (`paths-to-exclude: /internal/**`). Mọi endpoint lọc theo tenant (tenant khác → 404 `RETURN_NOT_FOUND`).

- **`GET`** (inventory, 10 §4.1) → `ReturnView`: `{returnId, orderId, orderNumber, status, reason, refundAmount, currency, paymentId, refundId, refundStatus, stockReturnStatus, stockOperationId, requestedBy, approvedBy, decidedAt, decisionReason, createdAt, updatedAt, items:[{returnItemId, orderItemId, productId, sku, productName, unitCode, quantityScale, soldQuantity, unitPrice, lineTotalAmount, requestedQuantity, approvedQuantity, approvedRefundAmount, receivedQuantity, refundedQuantity}]}`. `receivedQuantity` là số **cộng dồn** đã nhận. Status nhận hàng được: `APPROVED`, `PROCESSING` (khớp hằng `RECEIVABLE` của inventory).
- **`POST /stock-received`** (inventory, 10 §4.2) body `{items|lines:[{returnItemId, receivedQuantity (alias alreadyReceivedQuantity)}], stockOperationId}`. Số **cộng dồn**; chỉ tăng, số nhỏ hơn hoặc bằng số đã ghi thì bỏ qua (idempotent, không thêm history). Lỗi: 400 `RECEIVED_LINES_REQUIRED`, `RETURN_ITEM_NOT_FOUND`, `INVALID_QUANTITY`; 409 `RETURN_NOT_APPROVED`, **`RECEIVED_EXCEEDS_APPROVED`** (`fieldErrors[returnItemId]`). Không gọi ngược inventory. 200 `ReturnView`.
- **`POST /refund-result`** (payment, cho provider bất đồng bộ sau này) body `{refundId, status: SUCCEEDED|FAILED}`. 400 `INVALID_REFUND_RESULT`; 409 `RETURN_NOT_APPROVED`, `REFUND_NOT_EXPECTED` (refund NONE), `REFUND_MISMATCH` (refundId khác cái đã ghi). Đã SUCCEEDED hoặc trùng trạng thái + refundId → trả nguyên, không ghi gì (idempotent). Hiện payment chưa gọi endpoint này (14 §6: mọi refund SUCCEEDED ngay trong response).

## 3. Máy trạng thái

Phiếu trả (`return_requests.status`):

```
REQUESTED --reject--> REJECTED
REQUESTED --approve--> APPROVED     (tiền chưa về: refund PENDING/FAILED)
                    \-> PROCESSING  (tiền đã xong: SUCCEEDED hoặc NONE; chờ hàng)
APPROVED  --refund SUCCEEDED--> PROCESSING, hoặc COMPLETED nếu hàng đã RECEIVED
PROCESSING --stock RECEIVED--> COMPLETED
```
`settle(refundStatus, refundAmount, stockStatus)`: COMPLETED khi tiền xong **và** hàng `RECEIVED`; PROCESSING khi chỉ tiền xong; còn lại APPROVED. Hàng có thể về trước tiền (phiếu vẫn APPROVED, `stockReturnStatus=RECEIVED`). `stock_return_status`: PENDING → PARTIAL → RECEIVED (theo từng dòng so với `approved_quantity`; dòng duyệt 0 coi như đã đủ). `refunded_quantity = approved_quantity` khi tiền xong.

Đơn (`orders.status`), tính lại sau approve / refund result / stock received:
- còn phiếu `APPROVED` hoặc `PROCESSING` → `RETURN_PROCESSING`;
- không còn phiếu mở: mọi dòng đã trả đủ (theo `approved_quantity` của phiếu COMPLETED) → `RETURNED`; có dòng trả một phần → `PARTIALLY_RETURNED`; chưa có gì → `COMPLETED`.
- `RETURNED` không tạo phiếu mới được (409 `ORDER_NOT_RETURNABLE`). Reject không đổi trạng thái đơn.

Mỗi bước ghi `order_history`: `RETURN_REQUESTED`, `RETURN_APPROVED`, `RETURN_REJECTED`, `RETURN_REFUND_RESULT`, `RETURN_STOCK_RECEIVED` (details jsonb, `source_service` cho callback nội bộ).

## 4. Kết quả test

| Bộ test | Số | Kết quả | Nội dung |
|---|---|---|---|
| `ReturnAuthWebTests` (filter thật, không DB) | 4 | PASS | create cần JWT + `sales.return.create` + Idempotency-Key; approve/reject/retry cần `sales.return.approve`; GET nhận một trong ba quyền; `/internal/returns` cần secret + tenant, JWT không vào được |
| `ReturnsIntegrationTests` (PG, stub payment) | 4 | PASS | xem dưới |
| Các bộ khác của module (T11, T12, cũ) | 75 | PASS | không sửa |

`ReturnsIntegrationTests`:
1. `cumulativeQuantitiesProratedRefundsAndOrderStatus`: dòng A 3 cái/100.00, dòng B 2 cái/50.00. R1 trả 1 A → 33.33, approve gửi đúng `POST /internal/refunds`, `Idempotency-Key: return:{id}`, `X-Tenant-Id`, `X-Actor-User-Id`, `X-Internal-Token`, amount, orderItemId; đơn `RETURN_PROCESSING`; nhận hàng → phiếu COMPLETED, đơn `PARTIALLY_RETURNED`. R2 yêu cầu 2 A chiếm phần còn lại → yêu cầu thêm 1 A bị 409 `RETURN_EXCEEDS_SOLD`; reject R2 (lần 2 → 409 `RETURN_ALREADY_DECIDED`, approve sau reject → 409); 3 A → 409. R3 1 A → 33.33, R4 1 A + 2 B → 33.34 (phần dư) + 50.00 = 83.34, tổng dòng A = 100.00. Đơn giữ `RETURN_PROCESSING` khi còn phiếu mở, cuối cùng `RETURNED`; tạo thêm → 409 `ORDER_NOT_RETURNABLE`.
2. `completesOnlyWhenRefundAndGoodsAreBothBackAndCallbacksAreIdempotent`: payment trả PENDING. Stock-received 1/2 → PARTIAL; gửi lại 1 và 0 không thêm history; 3 → 409 `RECEIVED_EXCEEDS_APPROVED`; 2 → RECEIVED nhưng phiếu vẫn APPROVED (tiền chưa về). refund-result refundId lạ → 409 `REFUND_MISMATCH`; SUCCEEDED → COMPLETED; gửi lại SUCCEEDED/FAILED không đổi gì; đơn `PARTIALLY_RETURNED`; `refundedQuantity` = 2.
3. `unreachablePaymentLeavesRefundPendingForRetryWithTheSameKey`: payment 503 → APPROVED + PENDING, không refundId, có trong `Store.pendingRefunds` (scheduler); retry → cùng key, SUCCEEDED, ra khỏi hàng đợi; retry lần nữa không gọi payment. Payment 409 có `errorCode` → `FAILED` + `refundErrorCode`.
4. `tenantIsolationIdempotentCreateAndTheInventoryContract`: replay cùng key → cùng returnId; cùng key khác body → 409; thiếu key → 400; dòng lạ → 400 `RETURN_ITEM_NOT_IN_ORDER`; 0.5 với scale 0 → 400 `INVALID_QUANTITY`. Tenant khác: create 404 `ORDER_NOT_FOUND`, GET/approve/internal GET/stock-received 404, list rỗng. Stock-received trước khi duyệt → 409 `RETURN_NOT_APPROVED`. `GET /internal/returns/{id}` đúng các trường inventory đọc; stock-received chỉ với `lines` → COMPLETED.

Lệnh (PG tạm 127.0.0.1:55432, trust auth; mỗi lớp test tự tạo schema riêng và xoá sau):
```
cd services/ragpos-common && ./mvnw -q -B install -DskipTests      # nếu chưa cài
cd services/order-service
SALES_TEST_JDBC_URL='jdbc:postgresql://127.0.0.1:55432/postgres?user=postgres' ./mvnw -B test
#   Tests run: 83, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS
./mvnw -B test
#   Tests run: 83, Failures: 0, Errors: 0, Skipped: 51 — BUILD SUCCESS
```

### Lỗi đã sửa khi review
1. `ReturnPersistence.list`: câu đếm `"SELECT count(*) FROM return_requests r" + where` thành `...rWHERE...` vì text block bỏ khoảng trắng đầu dòng → `GET /api/returns` luôn 500 (`BadSqlGrammarException`). Sửa thành `"... r\n" + where`. Phát hiện bởi test 4.

## 5. Cấu hình

`application.yaml` không cần sửa: include-paths đã có `/api/returns,/api/returns/**,/internal/returns/**`. Các key dưới đây đọc bằng `@Value`/điều kiện, không khai báo trong YAML; đặt qua biến môi trường.

| Key | Env | Mặc định | Ghi chú |
|---|---|---|---|
| `order.returns.payment-url` | `PAYMENT_SERVICE_URL` (fallback) hoặc `ORDER_RETURNS_PAYMENT_URL` | rỗng | rỗng = không có bean `RefundHttpClient`: approve vẫn chạy, refund giữ PENDING (log WARN) |
| `ragpos.security.internal-secret` | `INTERNAL_AUTH_SECRET` | rỗng | dùng cho cả gọi payment lẫn nhận inventory/payment |
| `order.returns.refund-retry.enabled` | `ORDER_RETURNS_REFUND_RETRY_ENABLED` | `false` | bật scheduler gửi lại refund PENDING chưa có refundId |
| `order.returns.refund-retry.interval-ms` | `ORDER_RETURNS_REFUND_RETRY_INTERVAL_MS` | 60000 | |
| `order.returns.refund-retry.batch-size` | `ORDER_RETURNS_REFUND_RETRY_BATCH_SIZE` | 20 | |
| `order.returns.refund-retry.min-age-seconds` | `ORDER_RETURNS_REFUND_RETRY_MIN_AGE_SECONDS` | 30 | chỉ lấy phiếu không đổi trong N giây (tránh đua với approve đang gọi) |

Lưu ý: `PAYMENT_SERVICE_URL` cũng là URL của `PaymentHttpClient` cũ (cash, Bearer `PAYMENT_INTERNAL_TOKEN`) và `QrPaymentHttpClient`; cùng một base URL payment là đúng.

## 6. Needs from T17

1. **compose, order-service:** `PAYMENT_SERVICE_URL=http://payment-service:<port>` (đã cần cho cash/QR), `INTERNAL_AUTH_SECRET` (cùng giá trị với payment và inventory), `ORDER_RETURNS_REFUND_RETRY_ENABLED=true` (khuyến nghị bật). Các biến JWT/auth như 11 §5.
2. **inventory-service:** `ORDER_SERVICE_URL=http://order-service:8083` để `ReturnSalesClient` gọi `GET /internal/returns/{id}` và `POST .../stock-received`; cùng `INTERNAL_AUTH_SECRET`.
3. **payment-service:** cùng `INTERNAL_AUTH_SECRET`; `/internal/refunds/**` đã nằm trong include-paths (14). Chưa cần `ORDER_SERVICE_URL` cho refund-result (payment chưa gọi).
4. **Gateway:** thêm route `/api/returns,/api/returns/**` tới order-service (hiện chỉ có `/api/orders/**`). Không route `/internal/**`.
5. **Quyền (auth seed):** `sales.return.create` có ở OWNER, MANAGER, SALES_STAFF; `sales.return.approve` **chỉ OWNER** (MANAGER phải được OWNER cấp qua `user_permissions`, theo chú thích seed 002). Không cần migration nếu PM chấp nhận.
6. **Migration:** không cần.

## 7. Vấn đề còn mở (cho T19)

1. **Gọi payment ngoài transaction:** nếu tiến trình chết giữa commit approve và lúc ghi kết quả, refund có thể đã tạo ở payment nhưng order vẫn PENDING không `refund_id`. Scheduler (nếu bật) hoặc nút retry gửi lại cùng `return:{id}` → payment replay trả cùng refund, tự lành. Nếu scheduler tắt thì phải retry tay.
2. **Refund PENDING đã có `refundId`** (provider bất đồng bộ) chỉ chờ `refund-result`; scheduler không hỏi payment. Hiện payment luôn SUCCEEDED ngay nên chưa xảy ra.
3. **Lỗi payment không đọc được body:** `RefundHttpClient` chỉ coi 400/404/409/422 là từ chối dứt khoát khi body parse được thành `ApiErrorResponse` đầy đủ (payment thật trả đúng dạng này). Body tối giản `{"errorCode":..}` (vd từ proxy) bị coi là UNAVAILABLE → PENDING, retry mãi. Thấy khi viết test với stub tối giản; client QR dùng record `Failure(errorCode)` riêng nên chịu được. Chưa sửa (chỉ ảnh hưởng body không chuẩn).
4. **Refund FAILED** không tự retry (scheduler chỉ lấy PENDING); người duyệt bấm `refund/retry`. Không có đường huỷ phiếu đã duyệt mà refund FAILED vĩnh viễn; phiếu treo APPROVED và đơn treo `RETURN_PROCESSING`. Cần quyết định nghiệp vụ.
5. **`refundAmount` lúc tạo** chỉ là ước tính (không tính phần dư của yêu cầu REQUESTED khác); số chính thức tính lại khi duyệt.
6. **Một refund cho mỗi return** (unique ở payment, 14 §6.3) khớp thiết kế: mỗi phiếu trả = một `returnId` = một refund.
7. **Đơn hoàn tất bằng QR:** refund dùng `orders.payment_id`; payment tự chọn provider (MOCK_VIETQR). Chưa test end-to-end với payment thật.
8. **Inventory gọi stock-received trong transaction đang giữ khoá tồn** (10 §6, fail-closed). Phía order khoá dòng `orders` + `order_items` + phiếu trả; cần T19 xem tác động khi nhiều phiếu nhận hàng cùng đơn.
9. Hai cơ chế xác thực song song trong order (như 11 §6.1): `/api/returns` dùng JWT + verify-session, lỗi dạng `ApiErrorResponse`.
