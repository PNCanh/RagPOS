# Demo Order/POS qua Postman

**Mục tiêu** là tạo một đơn nháp, chứng minh gửi lại cùng khóa không tạo đơn thứ hai, tra cứu rồi hủy và kiểm tra lịch sử. Chạy riêng thư mục **01 - Order** trên dữ liệu thử. Kịch bản tạo một đơn mới mỗi lần chạy và giữ lại đơn đã hủy để đối chiếu.

## Kế hoạch bàn giao

| Bước | Người phối hợp | Điều kiện hoàn tất |
| --- | --- | --- |
| 1. Chuẩn bị môi trường | Nam, Cảnh, Vĩ | Gateway, Auth, Order dùng DB thử và tài khoản có đủ quyền |
| 2. Chạy bộ demo | Nam | 11 kiểm tra ở thư mục 01 đạt, lưu orderNumber làm bằng chứng |
| 3. Đối chiếu giao diện | Thịnh, Nam | Tìm được đúng mã đơn trong CANCELLED, hiển thị đúng lý do và tổng tiền |
| 4. Mở rộng sang sản phẩm | Tuấn, người phụ trách Catalog, Nam | API sản phẩm thật sẵn sàng, đủ quyền giảm giá, thư mục 02 đạt |
| 5. Nghiệm thu thu tiền mặt | Nam, Tuấn, Thịnh | Thực hiện [kế hoạch Payment](../sales-payment/PAYMENT_MVP.md). Kiểm tra giữ hàng và báo cáo khi các dịch vụ sẵn sàng |

Gửi riêng từng phần trong [nội dung trao đổi](TRAO_DOI.md). Đối chiếu [hợp đồng API Order](../SALES_POS_INTEGRATION.md) khi nối giao diện.

## Chuẩn bị một lần

1. Dùng stack thử đã cập nhật hoặc chạy `./scripts/start-local.ps1` từ thư mục gốc trên máy có Docker Desktop và PowerShell. Script tạo cấu hình local nếu thiếu và khởi động cả stack. Không dùng DB thật của cửa hàng.
2. Trong Postman chọn Import cả [collection](RagPOS.postman_collection.json) và [environment](Local.postman_environment.json). Chọn môi trường **RagPOS Order - Local**. Đặt `baseUrl` là địa chỉ Gateway không có dấu / cuối, mặc định `http://localhost:8080`.
3. Dùng tài khoản thử đã kích hoạt có `sales.order.create`, một trong hai quyền `sales.order.read.own` hoặc `sales.order.read.all`, và `sales.order.cancel`. Tạo request đăng nhập riêng `POST http://localhost:8081/api/auth/login` với JSON gồm `identifier`, `password` và `tenantCode` nếu cần. Dùng địa chỉ Auth của môi trường nếu đổi cổng.
4. Trong Cookies của Postman lấy giá trị `ragpos_access_token` sau khi đăng nhập. Chỉ đặt vào giá trị **local** của `accessToken`, không thêm chữ Bearer. Không chia sẻ, export hay commit môi trường đã điền. Sau demo, gọi `POST /api/auth/logout` ở Auth bằng cùng phiên, xóa giá trị token và cookie thử.
5. Giữ `enableItems` và `enableCheckout` ở chuỗi `false`. Chọn thư mục **01 - Order** → Run, chạy một vòng theo thứ tự. Nếu bước tạo đơn lỗi, dừng và xử lý trước khi chạy bước sau.

## Kịch bản trình bày trong 3 phút

| Request | Thao tác và kết quả cần thấy |
| --- | --- |
| 1–2 | Tạo đơn nhận 201. Gửi lại cùng Idempotency-Key nhận 201 và cùng orderId. Request đầu tự sinh khóa mới cho mỗi lần chạy |
| 3–4 | Tìm đúng mã đơn nháp, xem chi tiết giỏ trống. Ba số tiền bằng 0, danh sách có updatedAt |
| 5–6 | Thử size=0 phải trả 400. Đơn chưa hoàn tất chưa có biên nhận nên trả 404. Đây là hai test mong đợi lỗi |
| 7 | Hủy với lý do “Demo POS”, nhận 204 |
| 8–10 | Tìm lại theo mã trong DRAFT được danh sách trống, trong CANCELLED có đúng một đơn. Chi tiết có cancelledAt và cancellationReason |
| 11 | Lịch sử gồm CREATE_ORDER và CANCEL_ORDER. Đơn hủy không được tính doanh thu |

Nếu bị ngắt giữa chừng, giữ lại ID và dùng request hủy cho chính đơn nháp thử đó. Khi trình bày chỉ chia sẻ mã đơn và kết quả test, tránh chụp headers hoặc cookies.

## Các thư mục chưa dùng trong buổi demo đầu

- **02 - Catalog** chỉ bật riêng khi có adapter sản phẩm thật. Điền `productId` của sản phẩm thử đang bán giá 25.000 VND, tài khoản cần thêm `sales.discount.manage`. Đặt `enableItems` thành `true`, chạy riêng thư mục 02. Bộ thử tạo nháp mới, thêm một sản phẩm, tăng lên hai, giảm cả dòng 5.000, kiểm tra tổng 45.000, xóa dòng rồi hủy. Tắt lại sau thử.
- **03 - Checkout** chứa mẫu ba API Sales hiện có. Giữ tắt cho tới khi có môi trường thử Inventory và Payment. Điền `checkoutOrderId` của đơn thử có hàng, `cashKey` duy nhất và `cashReceived` là số khách thực đưa. Gửi `0` cho đơn 0 đồng. Dùng đơn chưa hủy. Nếu kết quả thu chưa rõ, đối chiếu đơn và gửi lại cùng khóa, cùng số tiền.

- **04 - Recovery** chạy riêng khi mất khóa của đơn thử đã thu. Tắt `enableCheckout`, đặt `checkoutOrderId` và bật `enableRecovery=true`. Kỳ vọng 204 khi hoàn tất. Có thể gọi lại để kiểm tra không tạo thêm biên nhận. Nếu 409 hoặc 503 xem [hướng dẫn đối soát](../sales-payment/HOP_DONG.md). Tắt cờ sau thử.

## Khi demo bị gián đoạn

| Dấu hiệu | Kiểm tra |
| --- | --- |
| 401 hoặc 403 | Kiểm tra phiên, tenant, quyền đọc và hủy. Đăng nhập lại nếu hết hạn |
| 404 ngoài ca biên nhận | Kiểm tra URL Gateway, orderId và quyền xem đơn cùng cửa hàng |
| 503 khi tạo đơn | Kiểm tra kết nối Order → Auth và trạng thái các dịch vụ. Không cần Catalog khi tạo nháp |
| 503 khi thêm sản phẩm | Kiểm tra adapter Catalog và API sản phẩm |
| Thiếu trường tiền hoặc thời gian | Kiểm tra bản build Order đã có thay đổi mới trên nhánh feat/sales-pos |
