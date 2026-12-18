# Handoff 09 (T09): inventory-service, giữ hàng (stock reservations)

- **Trạng thái:** HOÀN THÀNH (code và test không cần PG đều PASS). Test PostgreSQL đã viết nhưng **chưa chạy**: máy không có Postgres, Docker daemon tắt. Cần chạy lại khi có DB (xem §5).
- **Người thực hiện:** Claude opus subagent, nhánh `merge/conflict-pr11-pr15`. Chưa commit.
- **Phạm vi:** chỉ `services/inventory-service/**` và file này.
- **Căn cứ:** `06-design-service-loop.md` §1 D7, D11, D12; §2 bước 3, 4, 6, 7; §3 inventory; §4 T09; §6 (secret dùng chung). `07-ragpos-common.md`.

## 1. File thay đổi

| File | Loại | Nội dung |
|---|---|---|
| `pom.xml` | sửa | Thêm `com.ragpos:ragpos-common:0.0.1-SNAPSHOT` |
| `src/main/resources/application.yaml` | sửa | `inventory.order.base-url`, `inventory.reservation.*`, khối `ragpos.security` (bật, include-paths chỉ `/internal/inventory/reservations/**`), `ragpos.outbox.enabled=false`; profile `test`: jwt/secret test, `session-check: local`, tắt scheduler giữ hàng. Giữ nguyên `springdoc` (`${SWAGGER_ENABLED:true}`, `paths-to-exclude: /internal/**`) |
| `adapter/in/web/WebMvcConfig.java` | sửa 1 dòng | `.excludePathPatterns("/internal/inventory/reservations/**")` cho interceptor cũ. **Không sửa** `InternalServiceAuthInterceptor` |
| `adapter/in/web/InternalReservationController.java` | mới | 5 endpoint (§2) |
| `adapter/in/web/ReservationRequestErrorAdvice.java` | mới | Advice chỉ áp cho controller trên: JSON hỏng / UUID sai / thiếu header → 400 `INVALID_REQUEST` theo dạng `ApiErrorResponse` của ragpos-common |
| `application/command/ManageReservations.java` | mới | Kiểm tra đầu vào, gọi store, logic quyết định hết hạn |
| `application/port/out/ReservationStore.java` | mới | Port + record (`ReservationView`, `CommitResult`, ...) |
| `application/port/out/OrderPaymentStateClient.java` | mới | Port hỏi order `payment-state` (`Found`/`NotFound`/`Unreachable`) |
| `adapter/out/persistence/JdbcReservationStore.java` | mới | SQL (JdbcClient) + `IdempotencyService` của ragpos-common |
| `adapter/out/client/SalesHttpClient.java` | mới | `InternalRestClientFactory` → `GET {ORDER_SERVICE_URL}/internal/orders/{id}/payment-state` |
| `adapter/in/scheduler/ReservationExpiryScheduler.java` | mới | Mỗi 30 giây, lô 50 |
| Test mới | mới | `InternalReservationAuthWebTest`, `ManageReservationsTest`, `SalesHttpClientTest`, `ReservationPostgresIntegrationTest` |

Không thêm migration. Không sửa file ngoài phạm vi.

Helper ragpos-common đã dùng: `AuthenticationFilter` (shared secret), `AuthenticatedPrincipal` + resolver, `IdempotencyService`/`IdempotentRequest`, `DomainException` + `DomainExceptionHandler`, `ApiErrorResponse`, `InternalRestClientFactory` (+ `tenantHeaders`). Bean ragpos đều có tiền tố, không trùng với `globalExceptionHandler`/`outboxRelayScheduler` của inventory (context test nạp được).

## 2. Hợp đồng HTTP (T11 order, T13 payment cài client theo đúng mục này)

**Chung cho mọi endpoint `/internal/inventory/reservations/**`:**
- Header bắt buộc: `X-Internal-Token: ${INTERNAL_AUTH_SECRET}`, `X-Tenant-Id: <uuid>`. Tuỳ chọn: `X-Actor-User-Id: <uuid>` (ghi vào ledger/history), `X-Source-Service` (ghi vào `source_service`, cắt 50 ký tự). `InternalRestClientFactory.forBaseUrl(...)` tự gửi token và source; mỗi request thêm `tenantHeaders(tenantId, actorId)` (bỏ giá trị rỗng).
- Thiếu hoặc sai token → **401** `INVALID_INTERNAL_TOKEN`. Thiếu `X-Tenant-Id` → **403** `TENANT_REQUIRED`. `X-Tenant-Id` không phải UUID → 400 `INVALID_HEADER`.
- Lỗi luôn có dạng ragpos-common: `{"status":409,"errorCode":"INSUFFICIENT_STOCK","message":"...","fieldErrors":{...},"timestamp":"..."}`. Client đọc `errorCode`.
- Đường dẫn này **không** còn đi qua interceptor credential-map cũ (`X-Internal-Service-Credential` không cần).
- Reservation của tenant khác → 404 `RESERVATION_NOT_FOUND`.

**`ReservationView`** (trả về bởi reserve, get, release, guarantee):
```json
{
  "reservationId": "uuid", "orderId": "uuid",
  "status": "ACTIVE|COMMITTED|RELEASED|EXPIRED",
  "expiresAt": "2026-12-16T02:15:00Z", "guaranteed": false, "requiresReconciliation": false,
  "createdAt": "...", "committedAt": null, "releasedAt": null, "releaseReason": null,
  "lines": [{"orderItemId": "uuid", "productId": "uuid", "quantity": 2.000}]
}
```

### 2.1 `POST /internal/inventory/reservations` (giữ hàng, bước 3)
- Header `Idempotency-Key` **bắt buộc**, ≤ 128 ký tự (đề xuất: id của op `RESERVE_ORDER` bên order). Thiếu → 400 `MISSING_IDEMPOTENCY_KEY`; dài quá → 400 `INVALID_IDEMPOTENCY_KEY`.
- Body: `{"orderId":"uuid","lines":[{"orderItemId":"uuid","productId":"uuid","quantity":2}]}`. `quantity > 0`, tối đa 3 chữ số thập phân và không vượt `quantity_scale` của sản phẩm. Mỗi `productId` và mỗi `orderItemId` chỉ xuất hiện 1 lần. Tối đa 500 dòng.
- **201** + `ReservationView` (`status=ACTIVE`, `expiresAt = now + RESERVATION_HOLD_MINUTES`, mặc định 15 phút).
- Cùng key + cùng body → 201 với cùng `reservationId` (replay). Cùng key + body khác → 409 `IDEMPOTENCY_KEY_REUSED`.
- Key khác nhưng đơn đã có hold ACTIVE → 201 trả **chính hold đó** (không so lại dòng hàng).
- 409 `INSUFFICIENT_STOCK`: `fieldErrors` = `{productId: "Khả dụng x < yêu cầu y."}`. Sản phẩm chưa có balance cũng tính là thiếu hàng.
- 409 `COUNT_LOCKED`: `fieldErrors` = `{productId: "..."}`, sản phẩm đang có phiên kiểm kê OPEN (`ActiveCountLockChecker`).
- 409 `ORDER_ALREADY_COMMITTED`: đơn đã có reservation COMMITTED.
- 400 `VALIDATION_ERROR` / `INVALID_QUANTITY` / `DUPLICATE_LINE`.
- 409 `OPERATION_IN_PROGRESS`: hiếm, khi replay gặp dòng chưa xong.
- Lần bị từ chối (409/400) không để lại dòng `operation_requests` → gọi lại cùng key sẽ chạy lại logic (D7).

### 2.2 `GET /internal/inventory/reservations/{reservationId}`
- **200** `ReservationView`; 404 `RESERVATION_NOT_FOUND`.

### 2.3 `POST /internal/inventory/reservations/{reservationId}/release` (bước 6)
- Body tuỳ chọn: `{"reason":"..."}` (cắt 500 ký tự; null → "Giải phóng giữ hàng").
- ACTIVE → trả hàng giữ về khả dụng, **200** `ReservationView` `status=RELEASED`.
- Đã RELEASED hoặc EXPIRED → **200** `ReservationView` hiện tại (idempotent, không ghi gì).
- COMMITTED → **409** `RESERVATION_COMMITTED`. 404 `RESERVATION_NOT_FOUND`.
- Không cần `Idempotency-Key`.

### 2.4 `POST /internal/inventory/reservations/{reservationId}/guarantee` (bước 4, payment gọi trước khi thu tiền mặt)
- Body: `{"orderId":"uuid","operationId":"uuid"}`. `orderId` bắt buộc (400 `VALIDATION_ERROR`); `operationId` tuỳ chọn, chỉ lưu vào `result_data`.
- Ghi `operation_requests(operation_type='GUARANTEE_RESERVATION', request_key=<reservationId>)`. Hold đã guarantee sẽ **không bao giờ** bị scheduler cho hết hạn.
- **200** `ReservationView` (`guaranteed=true`). Gọi lại (kể cả `operationId` khác) → 200.
- 409 `ORDER_MISMATCH` (orderId không khớp). 409 `RESERVATION_NOT_ACTIVE` khi hold RELEASED/EXPIRED (kể cả khi trước đó đã guarantee thành công rồi bị giải phóng). Hold đã COMMITTED mà trước đó đã guarantee → 200 (`status=COMMITTED`).
- Gợi ý cho T13: 200 → `true`, 409 → `false`, lỗi khác/timeout → không thu tiền.

### 2.5 `POST /internal/inventory/reservations/{reservationId}/commit` (bước 4, trừ kho)
- Body: `{"orderId":"uuid"}` bắt buộc.
- Idempotent **theo `reservationId`**: `operation_requests(operation_type='COMMIT_RESERVATION', request_key=<reservationId>)`. Header `Idempotency-Key` nếu có thì **bị bỏ qua**; gọi lại bao nhiêu lần cũng trả cùng kết quả.
- **200**:
```json
{"reservationId":"uuid","orderId":"uuid","stockOperationId":"uuid",
 "lines":[{"orderItemId":"uuid","productId":"uuid","transactionId":"uuid"}]}
```
  `stockOperationId` = `operation_requests.operation_id` (cũng là `stock_transactions.operation_id`). `transactionId` = id dòng SALE_OUT.
- 409 `ORDER_MISMATCH`; 409 `RESERVATION_NOT_ACTIVE` (RELEASED/EXPIRED); 404 `RESERVATION_NOT_FOUND`.
- Commit được phép cả khi `expiresAt` đã qua, miễn hold còn ACTIVE.

### 2.6 Hợp đồng inventory **gọi sang** order (T11 phải cài)
- `GET {ORDER_SERVICE_URL}/internal/orders/{orderId}/payment-state`, header `X-Internal-Token`, `X-Tenant-Id`, `X-Source-Service: inventory-service`.
- 200 body (thêm field khác vẫn được): `{"orderId":"uuid","orderStatus":"AWAITING_PAYMENT","paymentId":null,"paymentState":"NONE"}`. Thiếu `orderStatus` hoặc `paymentState` → coi như không liên lạc được.
- 404 khi tenant không có đơn này.

## 3. Cơ chế dữ liệu

- **Bảng dùng (đã có, không migration):** `stock_reservations`, `stock_reservation_items`, `reservation_history`, `inventory_balances`, `stock_transactions`, `operation_requests`, `outbox_events` (qua `OutboxStore` cũ).
- **Số lượng giữ:** `inventory_balances.reserved_quantity`; `available_quantity` là cột sinh `on_hand - reserved`. Mọi màn hình/API đọc balance cũ (`JdbcBalanceStore`, phiếu xuất dùng `available`) tự thấy hàng đã giữ, không cần sửa.
- **Reserve:** advisory lock `hashtextextended('inventory-reservation:'||tenant||':'||order)` → kiểm tra hold ACTIVE / COMMITTED → khoá balance theo `product_id` tăng dần `FOR UPDATE` → kiểm kê → scale → khả dụng → insert reservation + items → `reserved += q`, `version+1`, history `RESERVE`. Không đổi `on_hand` (S).
- **Release/Expire:** khoá reservation `FOR UPDATE` → khoá balance tăng dần → `reserved -= q`, `version+1`, history `RELEASE`/`EXPIRE` → status, `released_at`, `release_reason`.
- **Commit:** khoá reservation → khoá balance tăng dần → mỗi dòng: `on_hand -= q`, `reserved -= q`, `version+1`, insert `stock_transactions` `SALE_OUT` (`quantity_delta=-q`, before/after S và R, `order_id`, `order_item_id`, `reservation_id`, `operation_id`, `actor_user_id`, `source_service`, `reason`) như quy ước `JdbcVoucherStore`; history `COMMIT`; status COMMITTED; outbox `STOCK_BALANCE_CHANGED` (aggregate `STOCK_RESERVATION`). `available` không đổi khi commit nên không phát `LOW_STOCK_REACHED`.
- **Thứ tự khoá:** luôn reservation → balances; balance theo `product_id` tăng dần như code cũ, nên không deadlock với phiếu kho, kiểm kê, điều chỉnh.
- **Kết luận `StockCountPolicy`/`cutoff_version` (D12):** mở phiên kiểm kê (`JdbcStockCountStore.openSession`) đã khoá balance và **từ chối nếu sản phẩm có reservation ACTIVE** (`PRODUCT_HAS_ACTIVE_RESERVATION`); reserve khoá cùng balance rồi mới kiểm tra phiên OPEN (`COUNT_LOCKED`). Hai thao tác bị tuần tự hoá trên cùng row lock nên phiên kiểm kê OPEN và hold ACTIVE của cùng sản phẩm **không thể cùng tồn tại**. Commit cần hold ACTIVE, nên SALE_OUT không bao giờ xảy ra trong lúc phiên kiểm kê đang mở. `cutoff_on_hand`/`cutoff_version` vẫn đúng; không cần chặn commit. Ngoài ra `cutoff_version` hiện chỉ lưu làm bằng chứng, không code nào so sánh lại; điều chỉnh được duyệt cộng delta vào S **hiện tại** và đã chặn `ADJUSTMENT_BELOW_RESERVED`.
- **Hết hạn (D11):** `ReservationExpiryScheduler` (`fixedDelay` 30 s, lô 50) lấy hold `ACTIVE`, `expires_at <= now()`, `requires_reconciliation=false`, chưa guarantee, sắp theo `updated_at` (xoay vòng). Với từng hold, gọi order **ngoài transaction**:
  - `paymentState=NONE` và `orderStatus` ∈ {`AWAITING_PAYMENT`,`CANCELLED`} → `expireIfDue` (khoá lại row, kiểm tra lại ACTIVE/quá hạn/chưa guarantee) → EXPIRED.
  - Trạng thái khác, lỗi, timeout, 5xx → giữ nguyên, chỉ cập nhật `updated_at`.
  - 404 → giữ nguyên và đặt `requires_reconciliation=true` (không bị quét nữa, cần xử lý tay).
  - Lỗi của một hold không chặn các hold khác.

## 4. Cấu hình

| Key | Env | Mặc định |
|---|---|---|
| `inventory.reservation.hold-minutes` | `RESERVATION_HOLD_MINUTES` | 15 |
| `inventory.reservation.expiry-scheduler-enabled` | `INVENTORY_RESERVATION_EXPIRY_ENABLED` | true (profile test: false) |
| `inventory.reservation.expiry-poll-ms` / `expiry-batch-size` | — | 30000 / 50 |
| `inventory.order.base-url` | `ORDER_SERVICE_URL` | `http://localhost:8083` |
| `ragpos.security.enabled` | — | true |
| `ragpos.security.include-paths` | — | `/internal/inventory/reservations/**` (T10 thêm `/api/inventory/return-receipts/**`) |
| `ragpos.security.jwt-secret` | `JWT_SECRET` | **không có mặc định, bắt buộc** |
| `ragpos.security.internal-secret` | `INTERNAL_AUTH_SECRET` | rỗng (rỗng = mọi request giữ hàng bị 401) |
| `ragpos.security.auth-base-url` | `AUTHENTICATION_SERVICE_URL` | `http://localhost:8081` |
| `ragpos.outbox.enabled` | — | **false** (inventory có relay riêng) |

## 5. Kết quả test

Lệnh: `services/ragpos-common: ./mvnw -q -B install -DskipTests`, rồi `services/inventory-service: ./mvnw -q -B test` → BUILD SUCCESS. Tổng **86 test, 0 lỗi, 31 bỏ qua** (bỏ qua = 3 lớp test PG vì không có `INVENTORY_TEST_JDBC_URL`).

| Lớp test | Số test | Kết quả | Nội dung |
|---|---|---|---|
| `InternalReservationAuthWebTest` (H2, SpringBootTest + MockMvc có filter) | 6 | PASS | thiếu token → 401 `INVALID_INTERNAL_TOKEN`, service không bị gọi; token sai trên sub-path → 401; token đúng không cần credential cũ → 201/200; lỗi dạng ragpos (`errorCode`), UUID sai → 400 `INVALID_REQUEST`; thiếu tenant → 403; endpoint cũ `/internal/inventory/operations/**`, `/balances/initialize` vẫn do interceptor cũ chặn (401 `INVALID_INTERNAL_CREDENTIAL`, kể cả khi gửi `X-Internal-Token` đúng) |
| `ManageReservationsTest` | 6 | PASS | validate key/dòng/số lượng/trùng dòng; truyền hold-minutes, cắt source; quyết định expire; một lượt scheduler: expire / giữ / gắn cờ 404 / lỗi một hold không chặn hold khác |
| `SalesHttpClientTest` (HTTP stub thật) | 3 | PASS | đúng path, `X-Internal-Token`, `X-Tenant-Id`, `X-Source-Service`; 404 → NotFound; 503, body thiếu, mất kết nối → Unreachable |
| `ReservationPostgresIntegrationTest` | 9 | **BỎ QUA (chưa chạy)** | reserve + replay + hold ACTIVE theo đơn + key dùng lại với body khác; 409 INSUFFICIENT_STOCK/COUNT_LOCKED/INVALID_QUANTITY không để lại dấu vết; **6 luồng đồng thời cùng đơn → 1 hold, reserved = 5**; release idempotent; commit ghi SALE_OUT đúng S/R/version, replay trả y hệt, không ghi thêm; commit hold đã release → 409; guarantee + bảo vệ khỏi expiry; guarantee hold đã release → 409; expiry theo payment-state (NONE/PENDING/Unreachable/404/chưa quá hạn) |
| Test có sẵn (62) | 62 | PASS (22 PG cũ bỏ qua như trước) | không đổi |

Chạy test PG khi có DB đã migrate (bootstrap + `migrations/inventory_db/002..004`):
```bash
INVENTORY_TEST_JDBC_URL=jdbc:postgresql://localhost:5432/inventory_db \
INVENTORY_TEST_DB_USER=postgres INVENTORY_TEST_DB_PASSWORD=... ./mvnw -B test -Dtest=ReservationPostgresIntegrationTest
```

## 6. Needs from T17

1. **Env cho inventory-service** (compose*, `.env.example`):
   - `JWT_SECRET` (**bắt buộc**, ≥ 32 byte, cùng giá trị với auth). Thiếu biến này inventory **không khởi động được** vì `ragpos.security.enabled=true`.
   - `INTERNAL_AUTH_SECRET` (cùng giá trị với order, payment, auth).
   - `ORDER_SERVICE_URL=http://order-service:8083`.
   - `RESERVATION_HOLD_MINUTES=15` (tuỳ chọn).
   - `AUTHENTICATION_SERVICE_URL` (đã có).
   - `JWT_ISSUER` nếu khác `ragpos-auth`.
2. **Build:** inventory giờ phụ thuộc `ragpos-common`. Dockerfile riêng `services/inventory-service/Dockerfile` (build context riêng) sẽ không resolve được dependency → chuyển sang `services/Dockerfile` (cài ragpos-common trước). CI `verify.yml` phải `mvn install` ragpos-common trước khi test inventory.
3. **Gateway:** không cần route mới (chỉ endpoint `/internal/**`, không public).
4. **Migration:** không cần.

## 7. Vấn đề mở / lưu ý

1. **Test PG chưa chạy** (không có Postgres/Docker trên máy). SQL đã rà theo DDL `infra/postgres/sql/04_inventory.sql` + `common/operation_requests.sql` và mẫu `JdbcVoucherStore`/`CashPaymentPersistence`, nhưng cần chạy `ReservationPostgresIntegrationTest` trước khi merge.
2. **T11 cần biết:** scheduler chỉ expire khi `paymentState == "NONE"`. Nếu order trả `FAILED`/`EXPIRED` cho QR đã hỏng thì hold **không bao giờ** tự hết hạn. Đề xuất: `payment-state` trả `NONE` khi không có payment PENDING/SUCCEEDED còn hiệu lực. Hold kẹt vẫn được xoay vòng theo `updated_at` nên không chặn hold khác.
3. Hold có `requires_reconciliation=true` (order trả 404) vẫn ACTIVE, vẫn giữ hàng và chặn mở kiểm kê sản phẩm đó cho tới khi xử lý tay (release qua API vẫn được).
4. Khoảng hở giữa lúc scheduler hỏi order và lúc expire: nếu QR được tạo đúng trong khoảng này thì hold vẫn có thể bị expire. Tiền mặt an toàn nhờ guarantee (khoá cùng row). QR (T12/T13) nên guarantee hold trước khi tạo QR, hoặc commit xử lý `RESERVATION_NOT_ACTIVE` bằng cách reserve lại.
5. Replay `reserve` cùng key trả view **hiện tại** của hold (có thể đã RELEASED/EXPIRED), không tạo hold mới. Muốn giữ lại sau khi hold hết hạn thì order phải dùng key mới (PM đã chốt không làm `/reopen`).
6. `Idempotency-Key` của commit bị bỏ qua (khoá theo `reservationId`), khác gợi ý "IK = op CASH_CHECKOUT" trong design: an toàn hơn vì mỗi hold chỉ commit được đúng một lần dù order dùng key nào.
7. Lỗi validation của Spring (body JSON hỏng) trên endpoint giữ hàng dùng dạng ragpos; mọi endpoint cũ vẫn dùng dạng lỗi riêng của inventory (`code`, `rejectionClass`).
8. Không liên quan T09: `CountSessionExpiryScheduler` có sẵn chạy cả trong profile test (H2 không có bảng) nên log lỗi `STOCK_COUNT_SESSIONS not found` khi chạy test. Có từ trước, không ảnh hưởng kết quả; không sửa.

## Kiểm chứng của điều phối (Claude Opus, 2026-12-16)
- Chạy test Postgres trên PostgreSQL 16.11 tạm (`127.0.0.1:55432`), `inventory_test` nạp `sql/common/*`, `04_inventory.sql` và migration 002–004.
- Lần 1: 85/86 pass. `ReservationPostgresIntegrationTest` lỗi vì **bug trong test helper**: `dec()` dùng `stripTrailingZeros()` cho ra `1E+1` (scale âm). Đã sửa helper để đưa scale âm về 0; code sản phẩm không đổi.
- Trên DB sạch: **86/86 PASS, 0 skip**.
- MINOR, có sẵn trên main: test cũ `InventoryCorePostgresIntegrationTest.d510…` chỉ pass trên DB sạch, vì `claimDueBatch(10)` lấy event của mọi tenant; nếu DB còn event từ lần chạy trước thì test hỏng. CI cần dùng DB mới cho mỗi lần chạy. Ghi lại cho T19.
- Mở cho T11: scheduler hết hạn chỉ expire khi `paymentState` đúng bằng `NONE`, nên `payment-state` phải trả `NONE` khi không còn payment PENDING hoặc SUCCEEDED (kể cả khi QR đã FAILED/EXPIRED).
