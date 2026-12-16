# Sales/POS Order Service

## API cho Frontend

Gọi Sales qua Gateway tại `http://localhost:8080` khi chạy Compose local. Gateway chuyển nguyên đường dẫn `/api/orders` và các đường dẫn con sang Order Service. Khi chạy Gateway bên ngoài Docker, đặt `ORDER_SERVICE_URL` theo địa chỉ của Order Service. Order dùng `AUTHENTICATION_SERVICE_URL` để tra phiên và quyền hiện hành qua `GET /api/auth/me`.

Mỗi yêu cầu Sales hỗ trợ xác thực qua HttpOnly cookie `ragpos_access_token` (cùng cơ chế với `authentication-service` và `product-service`) hoặc header `Authorization: Bearer <access-token>`. Order chuyển thông tin phiên này sang `GET /api/auth/me` để xác minh tenant và quyền hiện hành. Token, tenant và ID người thao tác không nằm trong JSON của yêu cầu Sales.

| Method và đường dẫn | Header hoặc JSON bổ sung | Kết quả thành công | Quyền |
| --- | --- | --- | --- |
| `POST /api/orders` | `Idempotency-Key`; không cần body | `201`, `Location` và JSON `orderId`, `orderNumber`, `createdBy`, `createdAt` | `sales.order.create` |
| `GET /api/orders` | Query `orderNumber`, `status`, `createdFrom`, `createdTo`, `page`, `size` | `200`, `items`, `page`, `size`, `hasNext` | `sales.order.read.own` hoặc `sales.order.read.all` |
| `GET /api/orders/{orderId}` | — | `200`, trạng thái, các dòng và tổng tiền | Quyền đọc như trên |
| `GET /api/orders/{orderId}/history` | — | `200`, mảng gồm `action`, `oldStatus`, `newStatus`, `actorUserId`, `occurredAt` | Quyền đọc như trên |
| `GET /api/orders/{orderId}/receipt` | — | `200`, biên nhận có `completedAt`, `paymentId` và các dòng | Quyền đọc như trên |
| `POST /api/orders/{orderId}/items` | `{"productId":"00000000-0000-4000-8000-000000000001","quantity":2}` | `204` | `sales.order.create`, người tạo đơn |
| `PATCH /api/orders/{orderId}/items/{productId}` | `{"quantity":3}` | `204` | `sales.order.create`, người tạo đơn |
| `DELETE /api/orders/{orderId}/items/{productId}` | — | `204` | `sales.order.create`, người tạo đơn |
| `PUT /api/orders/{orderId}/items/{productId}/discount` | `{"amount":5000}`; `0` gỡ giảm giá | `204` | `sales.discount.manage`, trong cùng hộ kinh doanh |
| `POST /api/orders/{orderId}/confirm` | — | `204` sau khi đã giữ hàng | `sales.order.create`, người tạo đơn |
| `POST /api/orders/{orderId}/cancel` | `{"reason":"Khách đổi ý"}` | `204` sau khi hủy | `sales.order.cancel`, trong cùng hộ kinh doanh |
| `POST /api/orders/{orderId}/payments/cash` | `Idempotency-Key` và `{"cashReceived":50000}` khi bắt đầu thu | `204` khi đã hoàn tất hoặc phát lại thành công | `sales.order.create`, người tạo đơn |
| `POST /api/orders/{orderId}/payments/cash/recover` | Không cần body hay khóa ban đầu, chỉ dùng giao dịch đã lưu | `204` khi hoàn tất, `409` nếu không có lần thu phù hợp hoặc đã từ chối, `503` nếu chưa xác định hoặc chờ kho | `sales.order.create`, người tạo đơn |
| `GET /api/orders/products` | Query tùy chọn `q`, `barcode`, `limit` (`1`–`100`, mặc định `50`) | `200`, mảng sản phẩm `ACTIVE` của hộ kinh doanh từ Product Service | `sales.order.create` |
| `POST /api/orders/products/count-status` | `{"productIds":["00000000-0000-4000-8000-000000000001"]}` (`1`–`500` mã) | `200`, mảng trạng thái kiểm kê và cảnh báo điều chỉnh âm từ Inventory Service | `sales.order.create` |

Gửi `Content-Type: application/json` cho các yêu cầu có JSON. Mã lỗi cần xử lý gồm `400` dữ liệu sai hoặc thiếu khóa, `401` phiên thiếu hoặc không hợp lệ, `403` thiếu quyền, `404` không thấy tài nguyên trong phạm vi được phép hoặc chưa có biên nhận, `409` xung đột trạng thái, và `503` dịch vụ cần thiết chưa khả dụng. Nhiều lỗi nghiệp vụ trả Problem Details với `status` và `detail`. Frontend nên dựa vào mã HTTP vì các lỗi mặc định của Spring có thể dùng cấu trúc khác. Ví dụ lỗi giảm giá vượt thành tiền có thể trả `{"title":"Bad Request","status":400,"detail":"Discount amount cannot exceed the gross line amount"}`.

Ví dụ JSON cho một phản hồi chi tiết đơn nháp

```json
{
  "orderId": "b5a680f9-5d26-4477-91be-7486f8da15c7",
  "orderNumber": "POS-b5a680f9-5d26-4477-91be-7486f8da15c7",
  "createdBy": "27529ae6-1b9d-424e-9163-d40812cfd3ae",
  "createdAt": "2026-12-15T02:30:00Z",
  "updatedAt": "2026-12-15T02:32:00Z",
  "cancelledAt": null,
  "cancellationReason": null,
  "status": "DRAFT",
  "grossAmount": 25000.00,
  "discountAmount": 5000.00,
  "totalAmount": 20000.00,
  "currency": "VND",
  "items": [{
    "productId": "00000000-0000-4000-8000-000000000001",
    "sku": "SKU-001",
    "name": "Sản phẩm mẫu",
    "unit": "kg",
    "quantity": 2.000,
    "unitPrice": 12500.00,
    "grossAmount": 25000.00,
    "discountAmount": 5000.00,
    "totalAmount": 20000.00
  }]
}
```

- Danh sách, chi tiết và biên nhận đều trả tổng trước giảm (`grossAmount`), tổng giảm (`discountAmount`) và số tiền phải thu (`totalAmount`). `AWAITING_PAYMENT` là chờ thu tiền, `PAID_PENDING_STOCK` là đã ghi nhận thu tiền và đang chờ xuất kho, `COMPLETED` có đủ bằng chứng thanh toán và xuất kho.
- Mỗi dòng danh sách và chi tiết có `updatedAt` của đơn. Khi hủy, tải lại cả danh sách đang lọc để loại đơn khỏi `DRAFT` và hiển thị trong `CANCELLED`. Chỉ chi tiết đơn trả thời điểm hủy (`cancelledAt`) và lý do (`cancellationReason`). Hai trường này bằng `null` khi chưa hủy.
- Bộ lọc mã đơn khớp tiền tố, không phân biệt hoa thường. Khoảng `[createdFrom, createdTo)` dùng ISO 8601. `page` bắt đầu từ 0, `size` từ 1 đến 100 và mặc định 20. Danh sách sắp theo `createdAt DESC, orderId DESC`. Nếu có đơn mới, các trang theo offset có thể dịch chuyển. Sau một thay đổi, tải lại chi tiết và trang đầu của danh sách bằng bộ lọc đang mở. Dùng `hasNext` để biết có trang tiếp theo.
- Giữ nguyên khóa thanh toán và gửi lại sau timeout hoặc `503` khi chưa biết kết quả. Một khóa bị Payment từ chối dứt khoát tiếp tục trả `409` khi gửi lại. Chỉ dùng khóa mới cho một lần thu mới sau khi đã xác nhận lần trước bị từ chối. Phần hoàn tất tiếp tục xuất kho bằng cùng operation ID nếu đã ghi nhận thu tiền. Các dấu vết đã bị mã cũ ghi đè không thể khôi phục từ Sales DB.

## Hợp đồng còn thiếu với các dịch vụ

Các payload dưới đây mô tả dữ liệu cần thống nhất. Các đội sở hữu dịch vụ cần chốt đường dẫn nội bộ, cơ chế xác thực service-to-service và biểu diễn lỗi trước khi nối adapter.

| Dịch vụ | Trạng thái hiện tại | Hợp đồng cần có |
| --- | --- | --- |
| Authentication | Có đăng nhập và `GET /api/auth/me`. Order gọi Auth cho từng yêu cầu bằng cookie `ragpos_access_token` hoặc header Bearer để lấy UUID người dùng, tenant và quyền hiệu lực. | Đảm bảo triển khai cùng origin / chuyển tiếp cookie hoặc Bearer qua Gateway. |
| Product Catalog | Đã tích hợp `ProductCatalogHttpClient` gọi `GET /internal/products/{productId}?tenantId=...` và `GET /internal/products/lookup?tenantId=...&activeOnly=true` bằng `X-Internal-Service-Credential` (caller `order-service`). Xem [POS_PRODUCTS.md](../services/order-service/POS_PRODUCTS.md). | Khai báo `product-service` và cấp `ORDER_PRODUCT_CREDENTIAL` trên môi trường chạy chung. Kiểm tra lại giá theo `version` khi giữ hàng thuộc Phase 3. |
| Inventory | Đã tích hợp `InventoryCountHttpClient` gọi `POST /internal/inventory/products/count-status` bằng `X-Internal-Service-Credential`. Chưa có API `reserve`, `release`, `issue`. | Reserve nhận `tenantId`, `orderId`, `operationId`, danh sách dòng (`orderItemId`, `productId`, `quantity`); trả `reservationId` hoặc từ chối thiếu tồn. Release nhận các ID đơn và giữ hàng, trả xác nhận thành công kể cả khi gọi lại. Issue nhận thêm `operationId`, trả cùng `stockOperationId` cho mỗi lần thử lại. Timeout giữ nguyên các ID để đối soát. |
| Payment | Có Payment Service, API nội bộ và adapter HTTP phía Order. | Khoản thu mới cần cam kết giữ hàng của Inventory. Xem [hợp đồng Payment](sales-payment/HOP_DONG.md) về mã kết quả, thử lại, đóng đơn và khoản thu 0 đồng. |
| Reporting | Sales ghi `OrderCompleted` vào outbox trong giao dịch hoàn tất. Chưa thấy bộ gửi sự kiện hoặc consumer nghiệp vụ. | Giữ định danh sự kiện khi gửi lại. Reporting khử trùng qua inbox và lưu thông tin đơn, dòng, số tiền từ sự kiện. Chốt phương thức vận chuyển và cơ chế retry với nhóm Reporting. |
| API Gateway | Route `/api/orders` đã có. Kiểm thử HTTP kiểm tra đường dẫn gốc, đường dẫn con, query, Bearer và idempotency header. | Deploy cùng Order Service và kiểm tra readiness tại môi trường dùng chung. |
| Frontend | Giao diện POS dùng dữ liệu demo. | Tích hợp tuyến cùng origin, gọi API, đổi giảm giá từ cấp đơn sang cấp dòng, tải lại danh sách sau cập nhật. |

`OrderCompleted` v1 có metadata `event_type`, `schema_version`, `aggregate_type`, `aggregate_id` và định danh bản ghi outbox. Payload gồm `tenant_id`, `order_id`, `order_number`, `completed_at`, `currency`, `total_amount`, `payment_id`, `stock_operation_id` và `items`. Mỗi dòng có `order_item_id`, `product_id`, `sku`, `product_name`, `unit`, `quantity`, `unit_price`, `line_total_amount`. Reporting có thể ánh xạ các trường `sku`, `product_name`, `unit` vào các cột snapshot của mình. Đồng bộ số liệu đến Reporting vẫn cần bộ nhận thật.

## Chạy và demo

### Với các dịch vụ thật

1. Trên máy có Docker, tại thư mục gốc chạy `./scripts/start-local.ps1`. Nếu stack đã chạy từ bản cũ, build lại Gateway và Order bằng `docker compose --env-file .env.local-db -f compose.local.yaml up -d --build api-gateway order-service`.
2. Đăng nhập bằng tài khoản của hộ kinh doanh thử đã kích hoạt qua `POST http://localhost:8081/api/auth/login` với các trường `identifier`, `password` và tùy chọn `tenantCode`. Dùng một HTTP client có kho cookie và chuyển riêng giá trị cookie access thành header Bearer trong cùng phiên thử. Không in giá trị cookie hoặc ghi vào tài liệu.
3. Qua Gateway, tạo đơn bằng khóa duy nhất và lưu `orderId` từ `201`. Gửi lại cùng khóa để thấy cùng ID. Đọc chi tiết và gọi `GET /api/orders?status=DRAFT` để kiểm tra đơn xuất hiện trong danh sách.
4. Sau khi hợp đồng Catalog sẵn sàng, thêm sản phẩm của tenant từ Catalog, gọi `PATCH` để đổi số lượng rồi gọi `PUT .../discount` bằng phiên có quyền. Đọc lại để kiểm tra tiền gốc, khoản giảm và số phải thu.
5. Sau khi nối Inventory, xác nhận giữ hàng, nhập số tiền khách đưa và thu tiền với một khóa idempotency. Đọc `cashReceived` và `cashChange` từ biên nhận rồi tra theo `orderNumber` với `status=COMPLETED`. Đồng bộ Reporting cần đường chuyển sự kiện. Các bước thêm sản phẩm, giữ hàng và thu mới vẫn chờ hợp đồng Catalog và Inventory.

Ví dụ PowerShell 7 để đăng nhập, tạo và đọc đơn qua hai dịch vụ

```powershell
$authUrl = 'http://localhost:8081'
$salesUrl = 'http://localhost:8080'
$posSession = $null
$loginBody = @{
    identifier = Read-Host 'Email hoặc số điện thoại của tài khoản thử'
    password = Read-Host 'Mật khẩu của tài khoản thử' -MaskInput
} | ConvertTo-Json
try {
    Invoke-RestMethod -Method Post -Uri "$authUrl/api/auth/login" -ContentType 'application/json' -Body $loginBody -SessionVariable posSession | Out-Null
    $access = $posSession.Cookies.GetCookies([uri]$authUrl)['ragpos_access_token']
    $headers = @{
        Authorization = "Bearer $($access.Value)"
        'Idempotency-Key' = [guid]::NewGuid().ToString()
    }
    $order = Invoke-RestMethod -Method Post -Uri "$salesUrl/api/orders" -Headers $headers
    Invoke-RestMethod -Uri "$salesUrl/api/orders/$($order.orderId)" -Headers $headers
    Invoke-RestMethod -Uri "$salesUrl/api/orders?status=DRAFT" -Headers $headers
} finally {
    try {
        if ($posSession) {
            Invoke-RestMethod -Method Post -Uri "$authUrl/api/auth/logout" -WebSession $posSession | Out-Null
        }
    } finally {
        Remove-Variable loginBody,access,headers,posSession -ErrorAction SilentlyContinue
    }
}
```

### Với PostgreSQL thử và dịch vụ giả lập

Trỏ `SALES_TEST_JDBC_URL` vào PostgreSQL riêng cho kiểm thử trước khi chạy lệnh. Dùng database trống hoặc dành riêng cho thử nghiệm. Bộ kiểm thử tự tạo schema ngẫu nhiên và dọn schema do chính bộ kiểm thử tạo. Xem cách chuẩn bị môi trường tại [Báo cáo kiểm thử](BAO_CAO_KIEM_THU.md#demo-api-bán-hàng-ngày-14122026).

```powershell
Set-Location ./services/order-service
./mvnw.cmd -B verify
./mvnw.cmd '-Dtest=DraftOrderIntegrationTests#demonstratesCashSaleThroughHttpApiWithSafeStockRetry' test
Remove-Item Env:SALES_TEST_JDBC_URL
```

Ca demo gọi API tạo đơn, thêm sản phẩm, đổi số lượng, xác nhận, thanh toán, thử lại sau lỗi xuất kho và lấy biên nhận. Ca `exposesSavedDiscountAndCollectsOnlyTheServerCalculatedNetTotal` minh họa giảm giá và số tiền thực gửi tới Payment giả lập. Ca `keepsZeroTotalConsistentAcrossOrderReceiptAndReportingEvent` kiểm tra giảm 100% ở Sales với Payment giả lập. Các dịch vụ bên ngoài được giả lập, PostgreSQL chạy thật. Từ thư mục `services/api-gateway` chạy `./mvnw.cmd -B verify` để kiểm tra Gateway với HTTP downstream thử.

## Kết quả kiểm thử

| Phạm vi | Đạt | Lỗi | Bỏ qua |
| --- | ---: | ---: | ---: |
| Order Service trước thay đổi, gồm 24 ca PostgreSQL | 35 | 0 | 0 |
| Order Service sau thay đổi, gồm 26 ca PostgreSQL | 37 | 0 | 0 |
| API Gateway, gồm ca định tuyến HTTP với downstream thử | 2 | 0 | 0 |

Order và Gateway đều qua Maven `verify` và tạo được JAR. Trước khi sửa, ca hồi quy A → B → A → B thất bại do gọi Payment bốn lần dù hai khóa đầu đã bị từ chối dứt khoát. Sau khi sửa, ca này chỉ ghi nhận hai lần gọi Payment.

Kiểm tra bằng ba JAR thật và PostgreSQL tạm đã xác nhận Auth đăng nhập, Gateway chuyển tiếp yêu cầu tạo đơn, gửi lại khóa trả về cùng đơn, đọc chi tiết và lọc đơn nháp. Sau khi thu hồi quyền tạo đơn, cùng phiên nhận HTTP 403 khi tạo nhưng vẫn đọc được đơn. Sau khi đăng xuất, phiên cũ nhận HTTP 401. Máy kiểm thử chạy các JAR trực tiếp vì không có Docker CLI. Luồng từ thêm sản phẩm đến thanh toán và phát sự kiện sang Reporting vẫn cần các dịch vụ được nêu trong bảng hợp đồng.
