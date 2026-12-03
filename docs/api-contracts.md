# Hợp đồng API nội bộ giữa các service

Mọi endpoint `/internal/**` xác thực bằng header `X-Internal-Token` (= `INTERNAL_AUTH_SECRET`), kèm `X-Tenant-Id`, `X-Actor-User-Id` (người thao tác, có thể trống với job nền) và `X-Source-Service`. Lỗi trả về theo `ApiErrorResponse` chung: `{status, errorCode, message, fieldErrors, timestamp}`.

## Inventory ⇄ Sales: giữ hàng (FR-INV08, FR-POS06)

Sales gọi khi thu ngân xác nhận đơn; Inventory gọi ngược lại khi hết hạn giữ.

| Gọi | Endpoint | Yêu cầu | Trả về |
|---|---|---|---|
| Sales → Inventory | `POST /internal/reservations` + header `Idempotency-Key` = `orderId` | `{orderId, lines:[{orderItemId, productId, quantity}]}` | `201 {reservationId, status:"ACTIVE", expiresAt, lines:[{orderItemId, productId, quantity}]}`. Gọi lại cùng key → cùng kết quả. Thiếu hàng (all-or-nothing) → `409 {errorCode:"INSUFFICIENT_STOCK", fieldErrors:{<productId>: "Khả dụng X, cần Y"}}`. |
| Sales → Inventory | `POST /internal/reservations/{reservationId}/release` | `{reason}` | `200 {reservationId, status:"RELEASED"}`; đã RELEASED/EXPIRED → `200` (idempotent); đã COMMITTED → `409 RESERVATION_COMMITTED`. |
| Sales → Inventory | `POST /internal/reservations/{reservationId}/commit` + header `Idempotency-Key` = `orderId` | `{orderId}` | `200 {stockOperationId, lines:[{orderItemId, stockTransactionId}]}`; gọi lại không trừ thêm; sau RELEASE/EXPIRE → `409 RESERVATION_NOT_ACTIVE`. |
| Inventory → Sales | `GET /internal/orders/{orderId}/payment-state` | — | `200 {orderId, orderStatus, paymentId, paymentState}` với `paymentState ∈ NONE, PENDING, SUCCEEDED, FAILED, EXPIRED`. Scheduler hết hạn: `NONE/FAILED/EXPIRED` → EXPIRE giữ hàng; `SUCCEEDED` → `requires_reconciliation=true`, không giải phóng; `PENDING` → giữ nguyên, thử lại lần sau. |

Giữ hàng hết hạn sau 10 phút (`expires_at`), xem `decisions.md`.

## Payment ⇄ Sales (FR-POS07, FR-POS11)

| Gọi | Endpoint | Ghi chú |
|---|---|---|
| Sales → Payment | `POST /internal/payments` (+ `Idempotency-Key`) | `{orderId, method: CASH|QR, amount, currency, cashReceived}` → `201 PaymentView`. Tiền mặt thành công ngay; QR trả `qrPayload`, `expiresAt`, `PENDING`. Đơn đã thu → `409 PAYMENT_ALREADY_COLLECTED`. |
| Sales → Payment | `GET /internal/payments/{paymentId}`, `GET /internal/payments/by-order/{orderId}` | Trạng thái hiện tại (QR quá hạn tự chuyển `EXPIRED`). |
| Sales → Payment | `POST /internal/payments/{paymentId}/expire` | Hủy QR đang `PENDING` khi hủy đơn; đã kết thúc → `409 PAYMENT_NOT_PENDING`. |
| Payment → Sales | `POST /internal/orders/{orderId}/payment-result` | `{paymentId, status: SUCCEEDED|FAILED|EXPIRED}` → `200 OrderView`. Payment gọi sau khi commit trạng thái (tiền mặt, webhook áp dụng, hết hạn QR); best effort, POS vẫn poll `GET /api/orders/{id}/payment-status`. Sales idempotent: `SUCCEEDED` chỉ áp dụng khi tra lại Payment thấy giao dịch đã thu đúng đơn (ngược lại `409 PAYMENT_NOT_COLLECTED`), rồi commit giữ hàng → `COMPLETED` + outbox `OrderCompleted`; kho lỗi → `PAID_PENDING_STOCK`, scheduler Sales thử lại cùng key mỗi 30 s. `FAILED/EXPIRED` → đơn giữ `AWAITING_PAYMENT`, ghi lịch sử `PAYMENT_FAILED`, thu ngân chọn lại phương thức. |
| Sales → Payment | `POST /internal/payments/{paymentId}/refunds` | `{returnId, amount, currency, reason, items:[{orderItemId, returnItemId, productId, returnedQuantity, allocatedAmount}]}`; một refund cho mỗi `returnId` (gọi lại trả cùng `refundId`); tổng hoàn ≤ số đã thu. Phát outbox `RefundSucceeded`. |
| Report → Payment | `GET /internal/refunds/succeeded?since=&page=&size=` | Nguồn đối chiếu hoàn tiền. |
| Report → Sales | `GET /internal/orders/completed?since=&page=&size=` | Nguồn đối chiếu doanh thu: đơn `COMPLETED` (kể cả đã/đang trả hàng) theo `completedAt` tăng dần, `since` bao gồm; không gửi `X-Tenant-Id` → mọi tenant. Mỗi phần tử cùng dạng payload `OrderCompleted` (`tenantId, orderId, orderNumber, completedAt, currency, totalAmount, paymentId, stockOperationId, items[...]`). |
| Nhà cung cấp → Payment | `POST /api/payments/webhooks/{provider}` + header `X-Signature` (HMAC-SHA256 hex của body) | `{eventId, transactionId, status, amount, currency, paidAt}`; public path, lặp `eventId` bị bỏ qua. |
