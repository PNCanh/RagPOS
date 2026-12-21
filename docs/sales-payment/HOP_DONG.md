# Hợp đồng Order, Payment và Inventory

[Bản kế hoạch của Nam](README.md) · [Hợp đồng và runbook Inventory Phase 3](https://github.com/PNCanh/RagPOS/blob/57a90ac2c2165d62179b2e2b1e5863cf16a4d437/docs/sales-payment/TUAN_INVENTORY.md).

## Phía giao diện hiện có

Frontend gọi `POST /api/orders/{orderId}/payments/cash` qua Gateway, cần Bearer, `Idempotency-Key` và JSON `{"cashReceived":50000}` khi bắt đầu thu. Order kiểm tra phiên, quyền và người tạo đơn. Tổng tiền lấy từ đơn đã xác nhận. Xem [API Sales](../SALES_POS_INTEGRATION.md).

Thu ngân nhập số tiền khách thực đưa. Số này phải đủ để thanh toán và được lưu với khóa thử lại. Nếu gửi lại cùng khóa với số tiền khác, Order trả 409. Đơn 0 đồng gửi `{"cashReceived":0}` và lưu giao dịch 0 đồng cùng người xác nhận. Sau khi hoàn tất, biên nhận trả `cashReceived` và `cashChange`. Biên nhận lập trước thay đổi có thể thiếu hai giá trị này.

## Phục hồi sau khi mất phản hồi

Người tạo đơn có quyền `sales.order.create` gọi `POST /api/orders/{orderId}/payments/cash/recover` qua Gateway, không gửi tiền hoặc khóa mới. Order lấy operationId từ CASH_CHECKOUT của đơn. API không khởi tạo giao dịch hoặc gọi lại lệnh thu tiền.

| Trạng thái | Hành vi |
| --- | --- |
| AWAITING_PAYMENT và đã gửi thu | Order gọi `GET /internal/payments/cash/{tenantId}/{orderId}/{operationId}` bằng token nội bộ. Chỉ khi Payment xác nhận đã thu mới ghi paymentId và tiếp tục xuất kho |
| PAID_PENDING_STOCK | Thử xuất kho cùng operationId, bỏ qua Payment |
| COMPLETED với giao dịch tiền mặt thành công | Trả 204, không xuất thêm hoặc phát thêm sự kiện |
| Chưa có lần thu hoặc bị từ chối dứt khoát | Trả 409. Xác nhận nguyên nhân trước khi thu lại |

Tra cứu nội bộ trả 200 kèm paymentId và paidAt nếu thành công, 409 CASH_REFUSED nếu bị từ chối, 409 PAYMENT_PENDING khi chưa rõ, 404 nếu sai tenant, đơn hoặc mã thao tác. Hai trường hợp cuối được Order chuyển thành 503. Không coi 404 là bằng chứng chưa thu. Nếu còn khóa, thử lại yêu cầu gốc với cùng số tiền. Nếu mất khóa và lần tra cứu vẫn chưa rõ, dừng thu, đối chiếu với người phụ trách kho và Payment. Không sửa trạng thái DB hay giải phóng hàng thủ công.

## Giao tiếp nội bộ

### Order gọi Inventory

Order gửi reserve, release, issue, by-order và late-payment-alert bằng credential riêng
`ORDER_INVENTORY_CREDENTIAL`. Inventory cấu hình cùng giá trị cho danh tính `order-service`.
Với database Sales đã tồn tại, áp dụng
[`002_order_item_product_version.sql`](../../infra/postgres/migrations/sales_db/002_order_item_product_version.sql)
trước khi chạy Order mới. Dòng nháp cũ giữ version rỗng và Inventory vẫn kiểm tra giá.

- Reserve gửi giá đơn vị, đơn vị tính, độ chính xác số lượng và phiên bản Product nếu có. Khi nhận
  `PRICE_CHANGED_BEFORE_RESERVE`, Order trả 409 cùng giá hiện tại theo dòng, cập nhật nháp và chờ
  xác nhận lại bằng thao tác mới. Nếu giá mới làm tiền dòng thấp hơn giảm giá đã lưu, thu ngân
  cần chỉnh giảm giá trước khi xác nhận lại.
- Cash kiểm tra lượt giữ hiện tại còn `ACTIVE + VERIFIED` và còn hạn trước khi mở lần thu mới.
  Guarantee chuyển tiếp vẫn kiểm tra các điều kiện này nguyên tử khi Cash hoặc QR bắt đầu thu.
- Release gửi khóa `close-unpaid:{reservationId}` và chỉ khai báo đã khóa thu sau khi Payment xác nhận.
  Issue gửi operationId, paymentId, paidAt và các dòng của đơn. Nếu mất phản hồi, Order đối chiếu
  by-order với đúng reservation và các dòng xuất. Nếu bằng chứng chưa đủ, đơn giữ `PAID_PENDING_STOCK`
  và thử lại bằng cùng operationId. Nếu hàng đã được nhả mà có giao dịch thành công, Order gửi
  late-payment-alert để Inventory ghi cảnh báo.

### Xác minh và đóng thu khi reservation đến hạn

Inventory gọi `POST /internal/orders/{orderId}/verify-and-close-unpaid` với các header
`X-Internal-Service-Credential`, `X-Tenant-Id` và `Idempotency-Key`. Cấu hình credential riêng cho caller
Inventory qua `ORDER_INVENTORY_CLOSE_CREDENTIAL` ở Order. Body gồm `tenantId`, `orderId` và `reservationId`.
Giữ nguyên khóa cho mỗi reservation, ví dụ `close-unpaid:{reservationId}`. Cùng tenant và khóa nhưng đổi đơn
hoặc reservation trả `409 IDEMPOTENCY_KEY_REUSED`.

Order xác minh reservation thuộc đơn trước khi gọi Payment. Phản hồi HTTP 200 có `outcome`:

- `PAID` kèm `paymentId` và `paidAt`. Inventory giữ nguyên hàng để Order xuất kho.
- `CLOSED_UNPAID` sau khi Payment lưu dấu đóng theo đơn. Inventory có thể giải phóng reservation.
- `UNKNOWN` khi khoản thu đang xử lý hoặc kết quả chưa xác định. Inventory giữ nguyên hàng và thử lại cùng khóa.

Order lưu kết quả cuối và trả lại khi nhận cùng yêu cầu. Nếu mất phản hồi từ Payment sau khi dấu đóng đã
commit, lần gọi lại đọc kết quả từ cùng đơn. Dấu đóng ngăn cả tiền mặt và QR, vì vậy lần bán mới cần đơn mới.
Inventory cần chuyển worker hết hạn sang endpoint này trước khi dựa vào kết quả để nhả hàng.

### Nhận thông báo hết hạn từ Inventory

Inventory gửi `POST /internal/orders/events` với cùng credential và tenant như khi xác minh đóng thu.
`Idempotency-Key` bằng `eventId` trong `EventEnvelope`. Order nhận `RESERVATION_EXPIRED` phiên bản 1
từ `inventory-service`, với `aggregateType=RESERVATION` và `aggregateId=reservationId`.
Payload gồm `reservationId`, `orderId`, `expiredAt` và `reasonCode=EXPIRED`.

Inventory phát sự kiện sau khi xác nhận `CLOSED_UNPAID` và đã giải phóng hàng. Nếu reservation còn khớp
với đơn đang chờ thu, Order hủy đơn với lý do `RESERVATION_EXPIRED` và ghi lịch sử. Sự kiện của
reservation cũ được lưu và bỏ qua. Nếu đơn đã có thông tin thanh toán cho cùng reservation, Order giữ
trạng thái đơn và lưu kết quả cần đối soát.

Order trả HTTP 204 sau khi PostgreSQL commit bản ghi nhận sự kiện và các thay đổi liên quan. Gửi lại cùng
tenant, `eventId` và payload trả 204 mà không ghi lịch sử lần hai. Dùng lại ID với payload nghiệp vụ khác
trả 409. Nếu commit thất bại, Inventory gửi lại cùng sự kiện và cùng khóa.

### Order gọi Payment

Order gọi Payment qua đường nội bộ bằng `Authorization: Bearer <PAYMENT_INTERNAL_TOKEN>`. Mỗi môi trường dùng khóa ngẫu nhiên riêng có ít nhất 32 ký tự base64url, cấu hình bằng biến môi trường hoặc kho bí mật. Payment dừng ngay khi khởi động nếu thiếu khóa hoặc sai định dạng. Giữ Payment trong mạng nội bộ, dùng HTTPS nếu lưu lượng rời mạng máy phát triển. Gateway chỉ chuyển tiếp API Order. ID người thao tác lấy từ phiên Auth đã xác minh và được lưu trong `initiated_by`, `confirmed_by`. Các ID bên dưới là UUID minh họa.

`POST /internal/payments/cash`

```json
{
  "tenantId": "00000000-0000-4000-8000-000000000001",
  "actorId": "00000000-0000-4000-8000-000000000002",
  "orderId": "00000000-0000-4000-8000-000000000003",
  "reservationId": "00000000-0000-4000-8000-000000000004",
  "operationId": "00000000-0000-4000-8000-000000000005",
  "amount": 45000,
  "currency": "VND",
  "cashReceived": 50000
}
```

| Kết quả nội bộ | Hành vi của Order |
| --- | --- |
| 200 với `{"paymentId":"00000000-0000-4000-8000-000000000006","paidAt":"2026-12-15T08:00:00Z"}` | Ghi PAID_PENDING_STOCK, xuất kho, ghi COMPLETED và outbox cùng transaction cuối. Trả 204 cho FE |
| 409 với mã CASH_REFUSED, chắc chắn chưa thu | Lưu từ chối cho khóa đó. Chỉ cho lần thu mới khi đã xác định nguyên nhân |
| 409 với mã OPERATION_MISMATCH hoặc ALREADY_PAID | Dừng và đối chiếu giao dịch gốc. Không chuyển thành từ chối chưa thu |
| 409 với mã PAYMENT_PENDING, timeout, 5xx hoặc chưa rõ kết quả | Giữ nguyên khóa và operationId. Trả 503 khi cần thử lại. Chờ đối soát trước khi thu thêm hoặc giải phóng hàng |

`POST /internal/payments/close-unpaid` nhận tenantId, orderId và actorId. Trả 204 khi đã chặn bền vững mọi lần thu mới, kể cả gọi lại. Đã thu hoặc còn giao dịch chưa rõ thì trả 409, mất kết nối thì 503. Chỉ sau 204 Order mới giải phóng giữ hàng và hoàn tất hủy. Hủy đơn nháp chưa giữ hàng theo luồng Sales hiện tại.

## Quy tắc bắt buộc khi triển khai

1. Phân biệt khóa từ FE với operationId do Order sinh. Payment lưu kết quả theo tenant, loại thao tác và operationId. Cùng ID nhưng khác đơn hoặc số tiền phải báo xung đột. Trả lại kết quả đã lưu trước khi kiểm tra lại hạn giữ kho.
2. Payment dùng khóa giao dịch PostgreSQL theo tenantId và orderId cho cả bắt đầu thu, hoàn tất và đóng đơn. Dấu đang xử lý được commit trước khi gọi Inventory. Thao tác đóng bị chặn khi kết quả chưa rõ. Kết quả thu và mã thanh toán được ghi trong cùng giao dịch.
3. Chỉ thu mới khi Inventory bảo đảm giữ hàng đúng đơn cho tới lúc xuất hoặc hủy. Nếu đã thu mà xuất kho lỗi, thử lại bước xuất với cùng operationId. Nếu FE mất khóa, đối chiếu trạng thái với Nam trước khi thao tác tiếp.
4. Khi hoàn tiền, khóa bản ghi thanh toán trong giao dịch cập nhật, giữ paid_at, giới hạn tổng đã hoàn và đang giữ để hoàn theo số đã thu. Một returnId dùng lại cùng refundId. Timeout không tự giải phóng khoản đang giữ.

## Bộ ca nghiệm thu chung

| Ca | Thao tác | Kết quả cần đối chiếu |
| --- | --- | --- |
| A | Tồn đầu 10, mua 2 × 25.000 đ, giảm cố định 5.000 đ cho cả dòng | Thu 45.000 đ, tồn cuối 8, một biên nhận và một lần cộng 45.000 đ |
| B | Mất phản hồi sau khi Payment đã ghi nhận, gửi lại cùng khóa | Cùng paymentId, chỉ một lần thu và xuất |
| C | Đã thu nhưng Inventory timeout | PAID_PENDING_STOCK, thử lại ra COMPLETED, không thu thêm |
| D | Hủy cùng lúc với thu | Hoặc hủy và giải phóng hàng, hoặc đã thu và không hủy. Không có cả hai |
| E | Hai lần bị từ chối dứt khoát A, B rồi gửi lại A, B | Chỉ hai lần gọi thu ban đầu, chưa xuất kho |
| F | Sai tenant, thiếu quyền hoặc giữ hàng hết hạn trước khi bắt đầu thu | Không ghi nhận thu mới, không xuất kho |
| G | Hoàn một sản phẩm của ca A hai lần cùng returnId | Nếu chia đều giảm giá, chỉ hoàn 22.500 đ một lần. Nếu nhận lại hàng bán được, tồn lên 9 |
| H | Gửi lại OrderCompleted cùng ID | Báo cáo chỉ ghi một đơn |
