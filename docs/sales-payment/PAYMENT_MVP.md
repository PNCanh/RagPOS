# Triển khai Payment tiền mặt

**Phụ trách: Nam · Ưu tiên P0 · Trạng thái: đã có module Payment, API nội bộ và adapter Order. Ca thu mới qua Inventory thật còn chờ hợp đồng giữ hàng.**

Mục tiêu đầu tiên là thu một đơn 45.000 đ qua Order, ghi nhận đúng người thu và trả lại cùng giao dịch khi mất phản hồi. Hủy và thu đồng thời chỉ có một kết quả hợp lệ. Mốc này có thể kiểm thử bằng PostgreSQL thật và Inventory giả lập trước khi các API kho sẵn sàng.

## Bắt đầu trong buổi đầu

1. Giữ nguyên phần Order đang sửa trong workspace. Khi bắt đầu code, tách thay đổi Payment khỏi phần demo và lấy mốc so sánh trên main. Chạy lại test Order với PostgreSQL riêng.
2. Gửi [yêu cầu phối hợp](README.md#việc-cần-chốt-ngay) cho từng người. Ưu tiên Tuấn xác nhận thời hạn giữ hàng, Vĩ xác nhận danh tính dịch vụ và Lương xác nhận DB thử. Thịnh và Cảnh có thể chuẩn bị UI và cấu hình song song.
3. Viết test hợp đồng [thu tiền và đóng đơn chưa thu](HOP_DONG.md). Bổ sung actorId từ phiên đã xác minh vào hai lời gọi Payment trong [ManageOrderLifecycle](../../services/order-service/src/main/java/com/ragpos/order_service/application/command/ManageOrderLifecycle.java) và [CompleteCashOrder](../../services/order-service/src/main/java/com/ragpos/order_service/application/command/CompleteCashOrder.java). Cập nhật test hiện có cùng lần sửa.
4. Tạo module Spring Boot Java 21, Maven tại `services/payment-service`. Dùng role riêng của payment_db. Nạp [baseline](../../infra/postgres/bootstrap.psql) vào môi trường thử mới, không chạy lại DDL trên DB đã dùng. Đích cuối buổi là module khởi động được và test đọc ghi giao dịch trên PostgreSQL đạt.

## Thứ tự giao mã dự kiến

Ước lượng cho một người, tính từ lúc bắt đầu. Thời gian chờ dịch vụ khác tính riêng.

| Mốc | Phạm vi Nam thực hiện | Bằng chứng trước khi chuyển mốc |
| --- | --- | --- |
| Ngày 1 · PR 1 | Module, kết nối DB, xác thực nội bộ theo quy ước nhóm, hợp đồng có actorId. Viết test giao dịch trùng trước khi làm phần ghi | Kiểm tra readiness, cô lập tenant, từ chối caller chưa xác thực. Giữ nguyên API công khai của Sales |
| Ngày 2 · PR 2 | Hai API nội bộ thu tiền và đóng đơn. Khóa theo đơn, lưu kết quả, xác nhận giữ hàng qua interface Inventory | Hai yêu cầu đồng thời không thu hai lần. Đóng trước thì thu bị chặn. Thu trước thì hủy bị chặn. Khởi động lại vẫn trả kết quả cũ |
| Ngày 3 · PR 3 | HTTP adapter trong Order, cấu hình local, thử lỗi mạng và phục hồi. Kiểm tra Order và Payment bằng hai DB riêng | Mất phản hồi sau khi ghi tiền vẫn trả cùng paymentId. Xuất kho lỗi không thu lại. Có biên nhận và một OrderCompleted sau khi hoàn tất |
| Khi có Catalog và Inventory thật | Nối API thật, thử qua Gateway và giao diện, đối chiếu cùng Report | Ghi rõ dịch vụ nào thực sự chạy. Không đánh dấu demo toàn hệ thống đạt khi kho còn giả lập |

## Quy tắc xử lý tiền

- Frontend tiếp tục gọi `POST /api/orders/{orderId}/payments/cash` với Idempotency-Key. Order lấy số phải thu từ đơn đã xác nhận. Payment chỉ nhận yêu cầu nội bộ đã xác thực. Không công khai API Payment qua Gateway.
- Thu ngân nhập số thực nhận qua `cashReceived`. Mức nhập phải đủ số phải thu. PostgreSQL lưu số nhận và tính tiền thừa. Đơn 0 đồng nhập `0` và ghi giao dịch 0 đồng cùng người xác nhận.
- Dùng [operation_requests](../../infra/postgres/sql/common/operation_requests.sql) để lưu kết quả theo tenant, loại thao tác và operationId. Lưu dấu vết nội dung yêu cầu để phát hiện cùng khóa khác số tiền hoặc khác đơn. Lưu kết quả từ chối dứt khoát. Không xóa kết quả cũ để nhận lần thu mới.
- Trong transaction ngắn, khóa chung theo tenant và order cho cả thu lẫn đóng, kể cả khi chưa có payments. Đề xuất khóa transaction PostgreSQL và dấu đóng bền vững theo đơn. Kiểm tra dấu đóng, giao dịch đã thu và thao tác đang xử lý. Ghi nhận thao tác trước khi rời transaction. Không giữ khóa khi gọi Inventory.
- Dùng lại operationId để phục hồi yêu cầu đang xử lý. Nếu mất kết nối, kiểm tra lại kết quả bằng cùng ID. Nếu chưa thể xác định, giữ đơn chờ đối soát, chặn lần thu mới và hủy. Không suy ra thất bại từ timeout. Nếu kho chưa bảo đảm giữ hàng tới lúc xuất, chưa bật thu thật.
- Khi kho xác nhận, khóa lại và kiểm tra đúng thao tác. Trong cùng transaction ghi payments, paid_at, initiated_by, confirmed_by và kết quả thao tác theo [schema](../../infra/postgres/sql/06_payment.sql). Giữ unique index một khoản đã thu trên mỗi đơn. Khi đóng thành công, lần gọi đóng sau trả lại thành công.
- Chỉ kết quả CASH_REFUSED chắc chắn chưa thu mới ánh xạ thành Optional.empty() ở Order. Phân biệt xung đột, đang xử lý và lỗi kết nối. Khi đã ghi tiền mà xuất kho lỗi, Order giữ PAID_PENDING_STOCK, thử lại xuất kho cùng mã. Chỉ cộng doanh thu từ OrderCompleted.

## Checklist nghiệm thu

- [ ] Chạy Maven verify ở Payment và Order với PostgreSQL thử, ghi số đạt, lỗi và bỏ qua. Không dùng DB khách hàng.
- [ ] Kiểm tra [ca A–F](HOP_DONG.md#bộ-ca-nghiệm-thu-chung) và cùng operationId nhưng khác số tiền, hai khóa khác nhau cùng đơn, mất phản hồi, khởi động lại giữa hai bước và hủy đồng thời.
- [ ] Ca A có một paymentId, amount 45.000 VND, đúng tenant, người thu, thời điểm và một lần xuất 2 sản phẩm. Ca bị từ chối không phát sinh doanh thu.
- [ ] Chạy lại thư mục 01 trong [Postman](../order-demo/README.md) để bảo đảm đơn nháp không phụ thuộc Payment. Chỉ bật 03 trên đơn thử có hàng khi đủ điều kiện. So sánh ID giao dịch, tồn và biên nhận.
- [ ] Trước demo, báo nhóm trưởng kết quả thật, phần còn mock và vướng mắc. QR, hoàn tiền và trả hàng có kế hoạch riêng sau mốc tiền mặt, trừ khi nhóm đổi ưu tiên.

## Chạy Payment local

Payment dùng `payment_db` đã được bootstrap và role `ragpos_payment_app`. Khi chạy Compose local, đặt một `PAYMENT_INTERNAL_TOKEN` ngẫu nhiên trong cấu hình môi trường riêng và đặt `PAYMENT_SERVICE_URL=http://payment-service:8086` cho Order. Từ thư mục gốc chạy `docker compose --env-file .env.local-db -f compose.local.yaml --profile payments up -d --build payment-service order-service`. Payment chỉ có cổng nội bộ. Readiness tại `/actuator/health/readiness` kiểm tra kết nối DB.

Khi chạy kiểm thử, đặt `PAYMENT_TEST_JDBC_URL` cho module Payment và `SALES_TEST_JDBC_URL` cho module Order. Dùng PostgreSQL dành riêng cho kiểm thử. Chạy `./mvnw.cmd -B verify` tại từng module. Bộ Payment sử dụng PostgreSQL thật và giả lập bảo đảm giữ hàng của Inventory. Module chạy thực tế chỉ thu khoản mới khi có adapter Inventory cung cấp cam kết giữ hàng. API đóng đơn chưa thu và phát lại kết quả đã lưu hoạt động độc lập với Inventory.

## Đối soát trong lúc chờ Inventory

1. Trước tiên đọc trạng thái đơn và làm theo [luồng phục hồi](HOP_DONG.md#phục-hồi-sau-khi-mất-phản-hồi). Không yêu cầu khách đưa lại tiền nếu chưa xác định kết quả. Nếu vẫn còn khóa và Payment kẹt ở PROCESSING, thử lại yêu cầu gốc với cùng khóa và số tiền sau khi kho hoạt động trở lại.
2. Khi cần điều tra, người vận hành có quyền đọc payment_db chạy câu lệnh dưới đây trong psql sau khi đặt biến `tenant_id` và `order_id` theo đơn đang đối soát. Cột operation_id bên dưới là mã Order gửi sang Payment, được lưu trong request_key. So sánh thời gian chờ với nhật ký Inventory cùng mã. Thời gian chờ lâu không tự xác định thành công hay thất bại.

```sql
SELECT request_key AS operation_id, status, updated_at,
       now() - updated_at AS elapsed, result_data ->> 'payment_id' AS payment_id
FROM operation_requests
WHERE tenant_id = :'tenant_id'::uuid AND operation_type = 'COLLECT_CASH'
  AND result_data ->> 'order_id' = (:'order_id'::uuid)::text
ORDER BY updated_at DESC;
```

3. Nếu đã SUCCEEDED, dùng chức năng phục hồi để Order nhận lại kết quả. Nếu không có bản ghi hoặc vẫn PROCESSING và mất khóa, giữ đơn để đối chiếu cả hai hệ thống. Không tự đánh dấu FAILED. Khi Inventory chưa tích hợp, đã ghi nhận thu tiền vẫn có thể trả 503 ở bước xuất kho.

## Kết quả xác minh

- Kiểm tra phục hồi qua Gateway, Order và Payment chạy bằng JAR thật, Auth giả lập, hai schema PostgreSQL thử. Dữ liệu đầu vào mô phỏng Payment đã lưu khoản thu nhưng Order mất phản hồi. Gọi phục hồi hai lần vẫn chỉ có một khoản thu và đúng paymentId. Cả hai lần trả 503 ở bước thiếu Inventory, Order giữ PAID_PENDING_STOCK. Bộ demo đơn nháp Newman đạt 11/11. Kịch bản hoàn tất xuất kho dùng Inventory giả lập trong test Maven.

- Maven `verify` đạt 9/9 ca Payment và 40/40 ca Order, không bỏ qua ca nào. Payment trả cùng giao dịch khi mở lại ứng dụng trên dữ liệu đã lưu. Ca 0 đồng, xác thực nội bộ và cạnh tranh giữa thu với hủy đã chạy trên PostgreSQL thử.
- Đã chạy Order và Payment thật qua HTTP trên hai PostgreSQL database riêng với Auth, Catalog và Inventory giả lập. Đơn 2 × 25.000 ₫, giảm 5.000 ₫, khách đưa 50.000 ₫. Payment lưu một khoản thu 45.000 ₫ và tiền thừa 5.000 ₫. Lần xuất kho đầu giả lập lỗi, Order trả 503 và giữ `PAID_PENDING_STOCK`. Gửi lại cùng khóa trả 204, có một biên nhận và một `OrderCompleted`.
- Chưa chạy demo qua UI hoặc Docker Compose. Luồng nhận đơn, giữ hàng và phát sự kiện đến Reporting bằng các dịch vụ thật còn phụ thuộc nhóm.
