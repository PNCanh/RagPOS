# Tra cứu sản phẩm và kiểm kê tại POS

Hai API nằm dưới `/api/orders`, hỗ trợ xác thực qua HttpOnly cookie `ragpos_access_token` hoặc `Authorization: Bearer <access-token>` và yêu cầu quyền `sales.order.create`. Order lấy tenantId từ phiên Auth. Không gửi thông tin xác thực nội bộ từ trình duyệt.

## Cấu hình riêng của Order

| Biến môi trường | Giá trị |
| --- | --- |
| PRODUCT_SERVICE_URL | URL gốc của Product. Ví dụ http://127.0.0.1:8086 khi chạy Product riêng trên máy |
| ORDER_PRODUCT_CREDENTIAL | Giá trị dành cho caller order-service trong product.internal-auth.credentials của Product |
| INVENTORY_SERVICE_URL | URL gốc của Inventory. Ví dụ http://127.0.0.1:8082 |
| ORDER_INVENTORY_CREDENTIAL | Giá trị dành cho caller order-service trong inventory.internal-auth.credentials của Inventory |

Cấp hai credential riêng qua cấu hình môi trường, giữ nguyên tên caller `order-service` trong bản đồ quyền bên nhận. Order chuyển credential tương ứng qua `X-Internal-Service-Credential`. Không dùng lại token Payment. Khi chạy JAR trên cùng máy, tránh để Product và Payment cùng chiếm cổng 8086. Trong container dùng địa chỉ dịch vụ có thể truy cập từ Order.

Thiếu một cặp URL và credential thì chức năng tương ứng trả 503. Order vẫn phục vụ danh sách và chi tiết đơn đã lưu. Các biến `PRODUCT_SERVICE_URL`, `ORDER_PRODUCT_CREDENTIAL`, `INVENTORY_SERVICE_URL` và `ORDER_INVENTORY_CREDENTIAL` đã được khai báo trong `compose.local.yaml` và `compose.yaml` (mặc định fail-closed khi chưa đặt credential).

## GET /api/orders/products

- Không nhập điều kiện để lấy tối đa 50 sản phẩm đang bán. Dùng `limit` từ 1 đến 100.
- `?q=tea` tìm theo tên hoặc SKU. `?barcode=0012` tìm mã chính xác, giữ số 0 đầu. Nếu gửi cả hai, Product áp dụng đồng thời hai điều kiện.
- Kết quả là mảng, rỗng nếu không khớp. Ví dụ một phần tử bên dưới.

```json
{
  "productId": "00000000-0000-4000-8000-000000000001",
  "sku": "TEA-01",
  "barcode": "0012",
  "productName": "Green Tea",
  "unitCode": "kg",
  "quantityScale": 3,
  "sellingPrice": 25000,
  "currency": "VND"
}
```

Khi thêm dòng qua `POST /api/orders/{orderId}/items`, gửi productId và quantity. Order đọc lại giá và đơn vị theo ID từ Product trước khi lưu. Sản phẩm không tồn tại hoặc đã ngừng bán trả 404. Thay đổi số lượng trên dòng đã lưu dùng giá tại thời điểm thêm. Kiểm tra lại giá khi giữ hàng thuộc giai đoạn tích hợp reservation.

## POST /api/orders/products/count-status

Gửi JSON với 1–500 ID. Order loại mã trùng trước khi gọi Inventory.

```json
{"productIds":["00000000-0000-4000-8000-000000000001"]}
```

Ghép kết quả bằng productId. Hiển thị thời hạn nếu đang kiểm kê, hiển thị cảnh báo riêng khi có điều chỉnh âm chờ xử lý.

```json
[{
  "productId": "00000000-0000-4000-8000-000000000001",
  "isBeingCounted": true,
  "countSessionExpiresAt": "2026-12-16T10:00:00Z",
  "hasPendingNegativeAdjustment": false
}]
```

Nếu gặp 503, hiển thị “Chưa xác định trạng thái kiểm kê”. Trạng thái này không xác nhận hàng còn đủ hoặc đã được giữ. Hai API trả 400 khi tham số không hợp lệ, 401 khi thiếu phiên hợp lệ và 403 nếu thiếu quyền.

## Kiểm tra

Chạy `./mvnw.cmd -B verify` trong order-service với SALES_TEST_JDBC_URL trỏ tới PostgreSQL thử. Khi Product đã có sản phẩm thử giá 25.000 đ, chạy thư mục 01 và 02 theo [hướng dẫn Postman](../../docs/order-demo/README.md). Chỉ dùng tài khoản và dữ liệu thử.
