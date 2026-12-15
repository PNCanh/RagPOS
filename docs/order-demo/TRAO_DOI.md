# Tin nhắn phối hợp Order/POS

Nam phụ trách Order/POS và Payment. Dùng các tin nhắn dưới đây cho demo đơn nháp. Xem [phân công phối hợp Payment](../sales-payment/README.md) cho đợt thu tiền mặt.

## Nhóm trưởng · Chốt phạm vi

Mình đang phụ trách Order/POS. Hiện mình đã có API tạo đơn, danh sách, lọc, chi tiết, lịch sử và hủy đơn nháp. Mình đang chuẩn bị cho nhóm thử qua Gateway. Nhờ bạn chốt giúp mình hai việc trước khi chia tiếp công việc.

1. Ai phụ trách API Product Catalog để lấy sản phẩm và giá bán? Hiện mình chưa có đầu mối xác nhận phần này.
2. Mình sẽ triển khai Payment tiền mặt trước. Bạn chốt giúp mình đợt demo đầu có cần nhập tiền khách đưa, xử lý đơn 0 đồng, QR hay hoàn tiền không nhé.

Trong lúc chờ, mình đề xuất nghiệm thu riêng luồng tạo → lọc → xem chi tiết → hủy đơn nháp. Bạn cho mình biết mốc demo và tiêu chí nào cần bổ sung nhé.

## Thịnh · Frontend

Thịnh ơi, mình gửi collection Order và file môi trường trống. Bạn chạy thư mục 01 trước rồi giúp mình nối màn hình hóa đơn với Gateway nhé. Mình cần thử tạo đơn, tìm theo mã, mở chi tiết, hủy và tải lại danh sách giữ nguyên bộ lọc. Đơn đã hủy phải rời danh sách DRAFT và xuất hiện ở CANCELLED. Lý do hủy nằm trong chi tiết.

Bạn dùng grossAmount, discountAmount và totalAmount do Sales trả. Giúp mình chốt với Vĩ cách chuyển cookie phiên thành Bearer ở phía server Next.js. Bạn gửi lại đường dẫn màn hình, mốc có thể test cùng và mã HTTP nếu gặp lỗi nhé. Không gửi token trong ảnh chụp.

## Tuấn · Inventory

Tuấn ơi, mình cần nối Order với Inventory. Bạn cho mình biết phía bạn đã có API giữ hàng, giải phóng và xuất kho đến đâu rồi nhé. Mình có thể gửi tenantId, orderId, operationId, danh sách productId và quantity khi giữ hàng. Mình cần reservationId khi giữ thành công, cách nhận biết thiếu hàng và kết quả khi gọi lại cùng mã thao tác sau timeout.

Bạn cho mình xin ví dụ request, response, thời hạn giữ hàng và mốc có thể thử chung. Bạn có phụ trách luôn API tra cứu SKU, tên, đơn vị, giá bán, currency, quantityScale và trạng thái sản phẩm không? Nếu chưa, mình sẽ nhờ nhóm trưởng chốt đầu mối. Khi có Catalog, mình muốn thử một sản phẩm giá 25.000 đ và một sản phẩm hết hàng.

## Vĩ · Authentication

Vĩ ơi, mình cần một tài khoản thử có quyền tạo, đọc và hủy đơn trong cùng cửa hàng để chạy thư mục 01. Bạn xác nhận giúp mình vai trò nào đã có sales.order.create, sales.order.read.own hoặc sales.order.read.all, và sales.order.cancel nhé. Để thử giảm giá sau này, mình cũng cần biết vai trò có sales.discount.manage.

Bạn cùng Thịnh xác nhận giúp mình cách lấy phiên từ cookie HttpOnly bên server để gọi Sales bằng Bearer. Mình muốn cùng bạn thử một phiên hết hạn, một tài khoản thiếu quyền hủy và một tài khoản thuộc cửa hàng khác. Nhờ bạn hướng dẫn tạo tài khoản thử qua kênh nội bộ, không gửi mật khẩu hay token vào nhóm.

## Lương · Database và Reporting

Lương ơi, bên mình đã ghi OrderCompleted v1 vào outbox của Sales khi hoàn tất đơn. Bạn xem giúp mình [payload hiện có](../SALES_POS_INTEGRATION.md) và xác nhận phía Report cần bổ sung trường nào, cách nhận sự kiện và khóa dùng để loại bản gửi trùng nhé. Ai sẽ phụ trách phần chuyển sự kiện từ outbox sang Report?

Mình đề xuất thử với đơn 2 × 25.000 đ giảm cả dòng 5.000 đ. Khi có luồng hoàn tất, gửi cùng sự kiện hai lần chỉ được ghi doanh thu 45.000 đ một lần. Đơn nháp và đơn hủy trong demo 01 không được tính doanh thu. Bạn cho mình biết cách đối chiếu theo orderId trên DB thử và mốc có thể kiểm tra chung nhé.

## Cảnh · Docs và Ops

Cảnh ơi, mình đã chuẩn bị collection Order và hướng dẫn demo. Bạn giúp mình xác nhận địa chỉ Gateway, Auth và cách khởi động môi trường thử chung nhé. Cần có bản Order mới trả updatedAt, grossAmount và discountAmount trên danh sách. Nếu Gateway hoặc Order đang dùng image cũ, nhờ bạn kiểm tra bản build trước khi nhóm demo.

Bạn thử chạy thư mục 01 trên môi trường sạch và cho mình biết bước nào cần bổ sung vào tài liệu. Nếu có lỗi, gửi mình tên request, mã HTTP và phiên bản đang chạy, nhớ che thông tin phiên. Đợt này chỉ cần luồng đơn nháp, chưa cần cấu hình Payment hoặc thay đổi RAG.
