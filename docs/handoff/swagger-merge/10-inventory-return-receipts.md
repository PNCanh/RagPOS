# Handoff 10 (T10): inventory-service, nhận hàng trả (return receipts, RETURN_IN)

- **Trạng thái:** DONE. 100 test, 0 lỗi, 0 bỏ qua (chạy trên PostgreSQL 16 tạm, DB mới `t10_inventory`).
- **Người thực hiện:** Claude sonnet subagent, nhánh `merge/conflict-pr11-pr15`. Chưa commit.
- **Phạm vi:** `services/inventory-service/**` (file mới + 1 dòng `application.yaml`) và file này. Không sửa file của T09 (`SalesHttpClient`, `JdbcReservationStore`, `ReservationRequestErrorAdvice`, `WebMvcConfig` giữ nguyên).
- **Căn cứ:** `06-design-service-loop.md` §2 bước 10, §3, §4 T10, §6; `07-ragpos-common.md`; `09-inventory-reservations.md`; tham chiếu `af5194d` (`ReturnReceiptService`, `SalesClient`, `InternalReturnController`).

## 1. File thay đổi

| File | Loại | Nội dung |
|---|---|---|
| `src/main/resources/application.yaml` | sửa 1 dòng | `ragpos.security.include-paths` = `/api/inventory/return-receipts/**,/internal/inventory/reservations/**` |
| `adapter/in/web/ReturnReceiptController.java` | mới | 3 endpoint, `@RequirePermission("inventory.return.receive")`, có `@Tag/@Operation` cho Swagger |
| `adapter/in/web/ReturnReceiptRequestErrorAdvice.java` | mới | JSON hỏng / UUID sai / thiếu header → 400 `INVALID_REQUEST` dạng `ApiErrorResponse` (chỉ cho controller trên) |
| `application/command/ManageReturnReceipts.java` | mới | Kiểm tra đầu vào (key, dòng, trùng, số âm, độ dài ghi chú) |
| `application/port/out/ReturnReceiptStore.java` | mới | Port + record view |
| `application/port/out/ReturnSalesPort.java` | mới | Port gọi order (snapshot trả hàng, báo đã nhận) |
| `adapter/out/persistence/JdbcReturnReceiptStore.java` | mới | SQL JdbcClient, `IdempotencyService` (op `RETURN_IN`), khoá balance, ledger, outbox, gọi order bước cuối |
| `adapter/out/client/ReturnSalesClient.java` | mới | `InternalRestClientFactory` → order `/internal/returns/**` |
| Test mới | mới | `ReturnReceiptPostgresIntegrationTest` (7), `ReturnReceiptAuthWebTest` (4), `ReturnSalesClientTest` (3) |

Không thêm migration; dùng bảng sẵn có `return_receipts`, `return_receipt_items`, `stock_transactions`, `inventory_balances`, `operation_requests`, `outbox_events`.

## 2. Hợp đồng HTTP của inventory (user JWT)

Xác thực: ragpos-common (`Authorization: Bearer` hoặc cookie `ragpos_access_token`, kiểm tra session từ xa), quyền `inventory.return.receive` (đã có trong seed `002_seed_auth_catalog.sql`, gán cho OWNER và WAREHOUSE_STAFF). Lỗi dạng `{"status","errorCode","message","fieldErrors","timestamp"}`.

### `POST /api/inventory/return-receipts`
- Header `Idempotency-Key` bắt buộc, <= 128 ký tự (thiếu → 400 `MISSING_IDEMPOTENCY_KEY`, dài → 400 `INVALID_IDEMPOTENCY_KEY`). Op `RETURN_IN`, `request_key` = key.
- Body: `{"returnId":"uuid","note":"...","lines":[{"returnItemId":"uuid","sellableQuantity":2,"damagedQuantity":1,"conditionNote":"..."}]}`. Số lượng null = 0, âm → 400 `INVALID_QUANTITY`; mỗi `returnItemId` một lần (400 `RETURN_ITEM_DUPLICATED`); tối đa 200 dòng; ghi chú <= 500.
- **201** `ReceiptView` (replay cùng key + cùng body cũng trả 201 với cùng `receiptId`; khác body → 409 `IDEMPOTENCY_KEY_REUSED`):
```json
{"receiptId":"uuid","returnId":"uuid","orderId":"uuid","status":"CONFIRMED","receivedBy":"uuid",
 "receivedAt":"...","note":"...","stockOperationId":"uuid","createdAt":"...",
 "items":[{"receiptItemId":"uuid","returnItemId":"uuid","orderItemId":"uuid","productId":"uuid",
           "saleTransactionId":"uuid","receivedQuantity":3.000,"sellableQuantity":2.000,
           "damagedQuantity":1.000,"conditionNote":"..."}]}
```
- Lỗi nghiệp vụ: 404 `RETURN_NOT_FOUND`; 409 `RETURN_NOT_RECEIVABLE` (trạng thái trả hàng khác `APPROVED`/`PROCESSING`); 400 `RETURN_ITEM_NOT_FOUND`; 400 `INVALID_QUANTITY` (quá `quantity_scale` hoặc sellable+damaged = 0); **409 `RECEIVED_EXCEEDS_APPROVED`** (`fieldErrors[returnItemId]`) khi sellable+damaged > approved - đã nhận; 409 `SALE_TRANSACTION_NOT_FOUND` / `SALE_TRANSACTION_MISMATCH`; 409 `COUNT_LOCKED`; 422 `QUANTITY_OUT_OF_RANGE`; **503 `ORDER_SERVICE_UNAVAILABLE`** (order không phản hồi), **502 `ORDER_SERVICE_ERROR`** (order trả 5xx hoặc body thiếu `ORDER_BAD_RESPONSE`); 4xx của order giữ nguyên mã và status (ví dụ 409 `RECEIVED_EXCEEDS_APPROVED`).
- Lần bị từ chối hoặc rollback không để lại dòng `operation_requests`, nên gọi lại cùng key sẽ chạy lại.

### `GET /api/inventory/return-receipts/{receiptId}` → 200 `ReceiptView`; 404 `RECEIPT_NOT_FOUND`.
### `GET /api/inventory/return-receipts?returnId=` → 200 mảng `ReceiptView` (mới nhất trước, tối đa 100; bỏ `returnId` thì lấy mọi phiếu của tenant). Cùng quyền `inventory.return.receive`.

## 3. Luồng và dữ liệu (một transaction)

1. `IdempotencyService.execute` (op `RETURN_IN`) → bên trong: advisory lock `inventory-return-receipt:{tenant}:{returnId}` (hai key khác nhau không nhận cùng phần còn lại).
2. `GET {order}/internal/returns/{id}` lấy snapshot; kiểm tra trạng thái; map dòng theo `returnItemId`.
3. Tìm SALE_OUT gốc theo `order_item_id` (khớp `product_id` và `order_id` của snapshot).
4. Khoá `inventory_balances` theo `product_id` tăng dần `FOR UPDATE` (giống `JdbcVoucherStore`/T09), rồi kiểm tra count lock.
5. Kiểm tra: sellable+damaged <= `approved - max(đã nhận theo order, tổng receipt CONFIRMED cục bộ)` (chặn snapshot cũ của order), đúng `quantity_scale`, > 0.
6. Ghi `return_receipts` (status `CONFIRMED`, `received_at=now()`), `return_receipt_items` (kèm `sale_transaction_id`), và với phần bán được ghi `stock_transactions` `RETURN_IN` (`quantity_delta=+sellable`, S before/after, R giữ nguyên, `receipt_item_id`, `operation_id`, `order_id`, `order_item_id`, `source_service='inventory-service'`), `on_hand += sellable`, `version+1`. Phần hư hỏng chỉ nằm ở `return_receipt_items.damaged_quantity`, không đổi tồn.
7. Outbox `STOCK_BALANCE_CHANGED` (aggregate `RETURN_RECEIPT`) nếu có dòng RETURN_IN, giống T09.
8. **Bước cuối:** `POST {order}/internal/returns/{id}/stock-received`. Mọi lỗi (4xx/5xx/timeout) ném `DomainException` → rollback toàn bộ (phiếu, ledger, balance, operation row, outbox). Fail-closed.

### Count lock (quyết định)
RETURN_IN bị **từ chối** khi sản phẩm (có `sellable > 0`) đang có phiên kiểm kê OPEN (`ActiveCountLockChecker.findActiveCountProductIds`, kiểm tra sau khi đã khoá balance), cùng quy tắc với phiếu nhập kho (`JdbcVoucherStore.createStockInVoucher`): 409 `COUNT_LOCKED`, `fieldErrors[productId]`. Dòng chỉ có hàng hư hỏng không đổi S nên không bị chặn bởi kiểm kê, nhưng vì balance vẫn được khoá nên không ảnh hưởng đúng đắn. Lý do: phiên kiểm kê chốt `cutoff_on_hand`; cộng S giữa chừng làm sai chênh lệch kiểm kê.

## 4. Hợp đồng T15 (order-service) PHẢI cung cấp

Bảo vệ bằng shared secret `X-Internal-Token`; header `X-Tenant-Id`, `X-Source-Service: inventory-service`, và `X-Actor-User-Id` (khi có).

### 4.1 `GET /internal/returns/{returnId}`
- 200 (field khác bị bỏ qua; khớp `ReturnView` của af5194d):
```json
{"returnId":"uuid","orderId":"uuid","orderNumber":"ORD-001","status":"APPROVED",
 "items":[{"returnItemId":"uuid","orderItemId":"uuid","productId":"uuid","productName":"...","unitCode":"cai",
           "approvedQuantity":2.000,"receivedQuantity":0.000}]}
```
- `status` phải là chuỗi; nhận hàng chỉ cho `APPROVED` hoặc `PROCESSING` (đổi hằng `RECEIVABLE` trong `JdbcReturnReceiptStore` nếu enum của T15 khác).
- `items` được chấp nhận cả tên `lines`; `receivedQuantity` được chấp nhận cả tên `alreadyReceivedQuantity` (số **cộng dồn đã nhận**, null = 0). `approvedQuantity` là số được duyệt trả.
- `orderItemId` + `productId` phải khớp SALE_OUT của inventory (`stock_transactions.order_item_id`).
- 404 khi tenant không có phiếu trả (`RETURN_NOT_FOUND`).

### 4.2 `POST /internal/returns/{returnId}/stock-received`
- Body: `{"items":[{"returnItemId":"uuid","receivedQuantity":3.000}],"lines":[...cùng nội dung...],"stockOperationId":"uuid"}`. **`receivedQuantity` là số CỘNG DỒN** (đã nhận trước + phiếu này) cho các dòng của phiếu này; dòng không có trong phiếu không được gửi. Inventory gửi cả `items` và `lines` để khớp bất kỳ cách đặt tên nào; order chỉ cần đọc một trong hai.
- Phải idempotent theo số cộng dồn (đặt `received = max(cũ, mới)` hoặc ghi đè nếu >= cũ), trả 2xx khi thành công. 4xx kèm `ApiErrorResponse` (`errorCode`) được chuyển nguyên mã tới người dùng và làm rollback phiếu. Order nên trả 409 `RECEIVED_EXCEEDS_APPROVED` nếu cộng dồn > approved.
- `stockOperationId` = `operation_requests.operation_id` của RETURN_IN (cũng là `stock_transactions.operation_id`). Phiếu chỉ có hàng hư hỏng vẫn gọi (không có ledger nhưng có `stockOperationId`).
- Lưu ý T15: lệnh này được gọi **trong** transaction của inventory (chưa commit). Order không được gọi ngược inventory trong handler này.

## 5. Kết quả test

`services/ragpos-common: ./mvnw -q -B install -DskipTests` rồi `services/inventory-service: INVENTORY_TEST_JDBC_URL=jdbc:postgresql://127.0.0.1:55432/t10_inventory ./mvnw -B test` (DB mới nạp `sql/common/*`, `04_inventory.sql`, migration 002-004) → **BUILD SUCCESS, 100 test, 0 lỗi, 0 bỏ qua** (T09 để 86, thêm 14).

| Lớp test | Số test | Kết quả | Nội dung |
|---|---|---|---|
| `ReturnReceiptPostgresIntegrationTest` | 7 | PASS | sellable tăng `on_hand` qua RETURN_IN (S/R/version, `receipt_item_id`, `operation_id`, `sale_transaction_id`, outbox), damaged không đổi tồn và không có ledger, `reportStockReceived` nhận số cộng dồn + `stockOperationId`, GET/list theo tenant; nhận vượt → 409 `RECEIVED_EXCEEDS_APPROVED` không ghi gì, không gọi order; snapshot cũ của order không cho nhận hai lần (chặn bằng tổng cục bộ); order lỗi (503) → rollback phiếu, items, ledger, operation_requests, outbox, balance và version, rồi cùng key thành công khi order phục hồi; replay cùng key (cả khi snapshot đã đổi) trả cùng receipt, 1 ledger, order chỉ gọi 1 lần; khác body → 409 `IDEMPOTENCY_KEY_REUSED`; sản phẩm đang kiểm kê → 409 `COUNT_LOCKED`; 404/409 trạng thái, dòng lạ, số lượng 0/lẻ, thiếu key, trùng dòng, SALE_OUT không có |
| `ReturnReceiptAuthWebTest` (H2) | 4 | PASS | không token → 401, thiếu quyền → 403 `PERMISSION_DENIED` (POST và GET), đủ quyền → 201/200, lỗi domain và body hỏng/UUID sai theo dạng ragpos |
| `ReturnSalesClientTest` (HTTP stub thật) | 3 | PASS | đường dẫn, `X-Internal-Token`, tenant, actor; parse `alreadyReceivedQuantity`; 404 → empty, 500 → 502, mất kết nối → 503; 4xx của order giữ `errorCode` |
| Các test có sẵn (T09 và cũ) | 86 | PASS | không đổi |

## 6. Needs from T17

1. Không cần env mới (dùng `JWT_SECRET`, `INTERNAL_AUTH_SECRET`, `ORDER_SERVICE_URL`, `AUTHENTICATION_SERVICE_URL` như T09).
2. **Gateway:** thêm route `/api/inventory/return-receipts/**` tới inventory-service nếu gateway chưa chuyển toàn bộ `/api/inventory/**` (kiểm tra route hiện có).
3. Migration: không cần. Quyền `inventory.return.receive` đã có sẵn trong seed auth, không cần seed thêm.

## 7. Vấn đề mở / lưu ý

1. **Phụ thuộc T15:** hai endpoint order ở §4 chưa tồn tại; đến khi T15 xong, POST thực tế trả 502/503 (fail-closed). Mọi test dùng stub.
2. `status` hợp lệ để nhận (`APPROVED`, `PROCESSING`) lấy từ af5194d; nếu T15 dùng tên khác thì sửa hằng `RECEIVABLE`.
3. Không có luồng nháp/xác nhận hai bước như af5194d: một POST tạo luôn phiếu `CONFIRMED` theo yêu cầu T10 (cột `DRAFT` của bảng không dùng).
4. Replay trả 201 giống lần đầu (không phân biệt được replay qua `IdempotencyService`).
5. Lời gọi HTTP sang order nằm trong transaction DB (giữ row lock balance và advisory lock trong thời gian gọi, timeout mặc định 2s kết nối + 5s đọc). Chấp nhận để có rollback fail-closed; không làm thay đổi hành vi các luồng khác ngoài việc tuần tự hoá cùng sản phẩm.
6. `InventoryCorePostgresIntegrationTest.d510` vẫn cần DB sạch (ghi chú T09); đã chạy trên DB mới.

## Kiểm chứng của điều phối (Claude Opus, 2026-12-16)
- Chạy lại trên DB inventory sạch: **100/100 PASS, 0 skip**. Phạm vi file: chỉ trong inventory-service (file mới và `application.yaml`).
- Ghi cho T19: lệnh gọi `stock-received` sang order nằm trong transaction đang giữ khóa balance (timeout 2s + 5s). Thiết kế cố ý chọn fail-closed; T19 cần đánh giá tác động lên throughput và nguy cơ lock chain.
- Ghi cho T15: phải phục vụ đúng hợp đồng ở §4. Handler `stock-received` không được gọi ngược lại inventory.
