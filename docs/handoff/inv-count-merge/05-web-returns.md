# 05 - Web trả hàng: chỉnh theo API backend của ta

Phạm vi: chỉ `web/` (features/returns/{api,screen}.tsx, features/sales/api.ts, features/inventory/api.ts, types/{order,return,inventory}.ts). Không đụng `services/`, không ghi index/HEAD.

## Từng lệnh gọi: trước và sau

| Gọi | Trước | Sau | Backend |
|---|---|---|---|
| Tìm đơn | `GET /api/orders?q=` , kiểu `PageResult<Order>` có dòng hàng | `GET /api/orders?orderNumber=&size=` , `OrderPage {items: Summary, page, size, hasNext}`; lọc trạng thái trả được ở client; khớp theo tiền tố, không phân biệt hoa thường | OrderController.java:55; DraftOrderPersistence.java:61; FindOrder.java (Summary/OrderPage) |
| Lấy dòng hàng của đơn | dùng luôn `items` từ list | thêm `GET /api/orders/{id}` khi chọn đơn (`orderApi.get`); kiểu `Order`/`OrderItem` theo `FindOrder.Result/Item` (name, unit, totalAmount, không có quantityScale; scale hiển thị cố định 3) | OrderController.java:75 |
| Tạo yêu cầu trả | `POST /api/returns` không header | thêm `Idempotency-Key` (bắt buộc, sinh bằng `newIdempotencyKey`, giữ nguyên khi retry cùng nội dung, đổi khi nội dung đổi). Body `{orderId, reason, items:[{orderItemId, quantity}]}` (`items` là alias của `lines`) | ReturnController.java:34; ManageReturns.create (IDEMPOTENCY_KEY_REQUIRED) |
| Danh sách trả hàng | kiểu `PageResult` (`totalItems`) | `ReturnPage` với `totalElements`/`totalPages` | ReturnController.java:44; ReturnView.Page |
| Xem / duyệt / từ chối | `GET /{id}`, `POST /approve {items,note}`, `POST /reject {reason}` | giữ nguyên (đã khớp); thêm `refundErrorCode?` vào kiểu | ReturnController.java:52,58,66 |
| Nhận hàng kho | `POST /api/inventory/return-receipts` không Idempotency-Key, body `{returnId, items, note}`, rồi `POST .../{id}/confirm` | MỘT lệnh `POST /api/inventory/return-receipts` + `Idempotency-Key` (cùng cơ chế giữ/đổi key), body `{returnId, note, lines:[{returnItemId, sellableQuantity, damagedQuantity, conditionNote}]}`; bỏ hẳn bước confirm (`confirmReturnReceipt` xóa); phiếu trả về `CONFIRMED` | ReturnReceiptController.java:41; ManageReturnReceipts.ReceiveRequest/LineRequest |
| Danh sách phiếu | không dùng, kiểu giả định PageResult | thêm `inventoryApi.listReturnReceipts(returnId?)` trả `ReturnReceipt[]` (List) | ReturnReceiptController.java:57 |

Ghi chú: `ReceiptStatus` còn `"CONFIRMED"`. `refund/retry` (ReturnController.java:75) chưa có UI, không thêm (ngoài yêu cầu).

## Kiểm tra
- `npx tsc --noEmit`: sạch (sau `npm run build`, vì `.next/types` cũ còn tham chiếu route `/products`, `/staff/audit` đã xóa).
- `npm run lint`: sạch.
- `npm run build`: thành công, các route giữ nguyên (gồm `/returns`).
- Chưa chạy docker/E2E.

## Rủi ro còn lại
1. CHẶN LẬP YÊU CẦU TRẢ TỪ UI: `GET /api/orders/{id}` và `/receipt` (`FindOrder.Item`) KHÔNG trả `orderItemId`, trong khi `POST /api/returns` chỉ nhận `orderItemId`. Không có endpoint công khai nào lộ id này (chỉ `/internal/orders/completed`, không route qua gateway). Web đã xử lý: `orderItemId` là optional, form hiện thông báo và khóa nhập số lượng khi thiếu. Cần PM quyết: thêm `orderItemId` vào `FindOrder.Item` (backend, một dòng) hoặc cho `LineBody` nhận `productId`. Hiện không sửa backend theo chỉ đạo.
2. `quantityScale` của dòng đơn không có trong API order; web dùng 3 chữ số thập phân cố định cho ô số lượng khi lập trả hàng.
3. Số lượng trả về từ BigDecimal: web ép `Number()` khi cộng tồn nhập lại; nếu backend serialize chuỗi thì vẫn đúng.
4. `PageResult` (`totalItems`) trong `types/inventory.ts` vẫn dùng bởi customers; không đổi.
