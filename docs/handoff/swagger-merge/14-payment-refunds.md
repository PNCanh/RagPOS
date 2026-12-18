# Handoff 14 (T14): payment-service refund, feed cho report, outbox RefundSucceeded

- **Trạng thái:** DONE. `./mvnw -B test` trong `services/payment-service` với Postgres 16 tạm: **45 test, 0 lỗi, 0 skip** (33 cũ + 12 mới).
- **Người thực hiện:** Claude sonnet, nhánh `merge/conflict-pr11-pr15`. Chưa commit.
- **Căn cứ:** 06 §1 D5, D6, D7; §2 bước 9, 11; §4 T14; 13 §2.6; 16 (hợp đồng feed/payload của report). Logic port từ `RefundService` của `af5194d`, viết lại bằng `JdbcClient` trên bảng sẵn có (`refunds`, `refund_items`, `payments`, `outbox_events`, `operation_requests`). **Không có migration, không sửa ragpos-common.**

## 1. File

| File | Loại |
|---|---|
| `application/command/Refunds.java` | mới: validate đầu vào, `Store` port, record `Request/Item/Create/Page` |
| `application/query/RefundView.java` | mới: read model |
| `adapter/out/persistence/JdbcRefundStore.java` | mới: transaction refund, idempotency, outbox, feed |
| `adapter/in/web/InternalRefundController.java` | mới: `/internal/refunds` |
| `src/main/resources/application.yaml` | thêm `/internal/refunds/**` vào `include-paths`, khối `ragpos.outbox` |
| Test mới: `RefundsTests` (unit 4), `RefundWebTests` (MockMvc 2), `RefundIntegrationTests` (PG 6) | |

## 2. Hợp đồng (header: `X-Internal-Token`, `X-Tenant-Id`; lỗi theo `ApiErrorResponse`)

**`POST /internal/refunds`** (tenant bắt buộc; `X-Actor-User-Id` bắt buộc, thiếu thì 400 `ACTOR_REQUIRED`; `Idempotency-Key` bắt buộc ≤128 ký tự, đề xuất `return:{returnId}`).
Body: `{paymentId, orderId, returnId?, amount, currency?, reason, items:[{orderItemId, returnItemId?, productId, returnedQuantity, allocatedAmount}]}`.
- `currency` rỗng thì lấy của payment. `items` có thể rỗng (`allocation_status=NONE`); tổng items = amount thì `COMPLETE`, nhỏ hơn thì `PARTIAL`, lớn hơn thì 400.
- 201 trả `RefundView` (gồm `refundId`, `status=SUCCEEDED`, `amount`, `currency`, `items`, `refundedAt`...).
- Một transaction: `IdempotencyService` (`operation_type=REFUND_CREATE`, hash gồm actor và nội dung) → `SELECT payments ... FOR UPDATE` → kiểm tra → insert `refunds` + `refund_items` → tăng `payments.refunded_amount` (đủ số tiền thì `status=REFUNDED`, ngược lại giữ `SUCCEEDED`) → `OutboxPublisher.publish(RefundSucceeded)`.
- Cash (không có `provider_name`) dùng provider `CASH`. Payment QR dùng `MOCK_VIETQR`, `provider_refund_id=MRF-<refundId>`. Cả hai SUCCEEDED ngay, nên **không cần callback sang order** (kết quả nằm ngay trong response). Chưa có hook callback vì không đáng.

| Mã | HTTP | Khi nào |
|---|---|---|
| `IDEMPOTENCY_KEY_REQUIRED`, `ACTOR_REQUIRED`, `VALIDATION_ERROR`, `INVALID_AMOUNT` (≤0, quá 2 chữ số thập phân, không làm tròn), `INVALID_CURRENCY`, `INVALID_ALLOCATION` | 400 | đầu vào sai |
| `TENANT_REQUIRED` | 403 | thiếu `X-Tenant-Id` |
| `PAYMENT_NOT_FOUND` | 404 | không có payment (kể cả khác tenant) |
| `PAYMENT_NOT_COLLECTED` | 409 | payment chưa thu (`paid_at` null hoặc status PENDING/FAILED/EXPIRED) |
| `PAYMENT_ORDER_MISMATCH` | 409 | `orderId` không khớp payment |
| `CURRENCY_MISMATCH` | 409 | khác tiền tệ payment |
| `REFUND_EXCEEDS_PAYMENT` | 409 | `refunded + reserved + amount > amount của payment` |
| `REFUND_ALREADY_EXISTS` | 409 | `returnId` đã có refund (khác Idempotency-Key) |
| `IDEMPOTENCY_KEY_REUSED` | 409 | cùng key, khác nội dung |

Replay cùng key và cùng nội dung trả lại đúng refund cũ (201), không ghi thêm dòng nào.

**`GET /internal/refunds/{id}`**: 200 `RefundView` hoặc 404 `REFUND_NOT_FOUND` (lọc theo tenant).

**`GET /internal/refunds/succeeded?since=&page=&size=`**: feed **đa tenant** cho report (không cần `X-Tenant-Id`, report không gửi). Lọc `status=SUCCEEDED AND refunded_at >= since`, sắp theo `refunded_at, refund_id`. `since` ISO-8601 (mặc định epoch), `page` từ 0, `size` mặc định 100, tối đa 500. Trả `{items, page, totalPages}`; mỗi item là `RefundView`, chứa đủ `tenantId, refundId, orderId, refundedAt, amount, currency, items[{orderItemId, returnedQuantity, allocatedAmount}]` như `SourceFeeds.SucceededRefund` (trường thừa được report bỏ qua). Report đã gửi `size=200`.

## 3. Outbox
- Payload `RefundSucceeded` (schema_version 1, aggregate `Refund`): `{tenantId, refundId, paymentId, orderId, returnId, refundedAt (ISO Instant, micro giây), amount, currency, items[{orderItemId, productId, returnedQuantity, allocatedAmount}]}`, camelCase, khớp `SucceededRefund` của report. Test đối chiếu từng trường.
- **DDL khớp** `OutboxPublisher`/`OutboxRelayScheduler` (cột `event_id, tenant_id, event_type, schema_version, aggregate_type, aggregate_id, payload, status, attempt_count, next_attempt_at, published_at, created_at`). `payment_db` đã tạo `outbox_events` qua `bootstrap.psql` dòng 120. Không cần adapter riêng.
- Bean `OutboxPublisher` của ragpos-common chỉ tồn tại khi `ragpos.outbox.enabled=true`. Để **không mất event** khi relay tắt, `JdbcRefundStore` dùng bean đó nếu có, nếu không thì tự `new OutboxPublisher(JdbcTemplate, ObjectMapper)`. Hàng luôn được ghi `PENDING`, relay bật sau sẽ gửi bù.
- Cấu hình: `ragpos.outbox.enabled=${RAGPOS_OUTBOX_ENABLED:false}`, `target-url=${REPORT_EVENTS_URL:}`, `source-service=payment-service`. Relay (và `@EnableScheduling` của ragpos-common) chỉ chạy khi `RAGPOS_OUTBOX_ENABLED=true`. Mặc định tắt, test cũng tắt. **Lưu ý:** enabled=true mà `REPORT_EVENTS_URL` rỗng thì relay khởi tạo lỗi, phải đặt cả hai.

## 4. Test

| Bộ | Số | Kết quả |
|---|---|---|
| Test cũ (cash 8 PG, QR 8 PG, QR unit/web, OpenAPI...) | 33 | PASS, chạy cả PG |
| `RefundsTests` | 4 | PASS: thiếu key/actor, amount sai scale, phân bổ vượt, trùng dòng, `allocation_status`, chuẩn hóa paging |
| `RefundWebTests` | 2 | PASS: sai secret → 401; feed không cần tenant; create thiếu tenant → 403, thiếu key → 400 |
| `RefundIntegrationTests` (PG) | 6 | PASS: over-refund 409 và hoàn đủ → `REFUNDED`; replay idempotent (1 refund, 1 outbox) + key reuse + returnId trùng; không thu/khác tiền tệ/khác order/không có payment; **8 luồng song song hoàn 30.000 trên 100.000 → đúng 3 thành công, tổng 90.000**; hình dạng payload outbox; feed phân trang đa tenant và `since` |

DB test: PostgreSQL tạm 127.0.0.1:55432, database riêng `t14_payment` (đã xóa sau khi chạy).

## 5. Needs from T17
1. **compose/.env payment-service:** `REPORT_EVENTS_URL=http://report-service:8085/internal/events`, `RAGPOS_OUTBOX_ENABLED=true` (cặp đi cùng nhau). Report phải nhận `X-Internal-Token` = `INTERNAL_AUTH_SECRET` chung.
2. **Order/report gọi payment** bằng `PAYMENT_SERVICE_URL` + secret chung (đã nêu ở 13 §4). Không route `/internal/**` qua gateway.
3. Migration: không cần.

## 6. Vấn đề còn mở
1. Mọi refund hiện SUCCEEDED ngay (cash và mock). Chưa có trạng thái PENDING/FAILED, `refund_reserved_amount` luôn 0, chưa có `refund` trong `PaymentProviderPort`. Khi có provider thật phải thêm đường bất đồng bộ và callback sang order.
2. `X-Actor-User-Id` bắt buộc (cột `requested_by NOT NULL`). Order phải gửi actor khi gọi (T15).
3. Một `returnId` chỉ có một refund (unique index `refunds_one_per_return_uq`); một lần trả hàng thứ hai của cùng phiếu phải dùng `returnId` khác hoặc đi chung một refund.
4. Feed offset-paging: refund mới chèn giữa lúc report đang phân trang có thể làm lệch trang. Vì đối soát lặp 5 phút và ingest idempotent nên chấp nhận được.
5. Feed là đa tenant, bảo vệ chỉ bằng secret chung (đúng quyết định PM §6).

## Kiểm chứng của điều phối (Claude Opus, 2026-12-16)
- Chạy lại trên DB sạch `coord_payment`: **45/45 PASS, 0 skip**. Phạm vi file: chỉ trong payment-service (file mới và `application.yaml`).
- Ghi cho T15: phải gửi `X-Actor-User-Id`, và mỗi `returnId` chỉ có 1 refund.
