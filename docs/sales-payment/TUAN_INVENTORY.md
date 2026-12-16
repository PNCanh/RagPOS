# Tuấn · Giữ hàng, xuất kho và Catalog

Tuấn ơi, mình cần thống nhất cách giữ hàng suốt thời gian thu tiền. Bạn xác nhận giúp mình phần Inventory và cho biết nhóm đã giao API Product Catalog cho ai chưa nhé.

## Nhờ bạn xác nhận

- [ ] Gửi đường dẫn, cách xác thực và mẫu phản hồi của các thao tác bên dưới. Xác nhận thời điểm giữ hàng hết hạn và cách bảo đảm giữ hàng không hết hạn giữa lúc kiểm tra và thu tiền.
- [ ] Reserve nhận tenantId, orderId, operationId và items gồm productId, quantity. Trả reservationId hoặc từ chối thiếu tồn. Gọi lại cùng thao tác trả cùng kết quả.
- [ ] Payment cần xác nhận reservationId thuộc đúng tenant và đơn, còn hiệu lực và được đảm bảo đến khi xuất hoặc hủy. Chốt cách xử lý nếu mất kết nối khi đang giữ hàng.
- [ ] Issue nhận tenantId, orderId, reservationId, operationId và trả stockOperationId ổn định. Release nhận tenantId, orderId, reservationId. Không vừa xuất vừa giải phóng cùng lượt giữ.
- [ ] Nếu bạn phụ trách Catalog, cho mình mẫu sản phẩm gồm productId, sku, name, unit, quantityScale, price, currency và trạng thái hoạt động. Nếu chưa có đầu mối, mình sẽ đưa ra nhóm chốt riêng.

## Phần Nam bàn giao

Mình viết adapter ở Order và Payment, gửi ID mẫu để đối chiếu. Nhờ bạn chuẩn bị sản phẩm giá 25.000 đ tồn 10 và một sản phẩm hết hàng trong môi trường thử.

## Cùng kiểm tra

Chạy A, C, D, F. Thử thêm đơn thiếu tồn phải dừng trước thanh toán. Sau khi hủy thành công, lượng khả dụng trở về mức trước khi giữ.

Xem [ca thử và hợp đồng đề xuất](HOP_DONG.md) và [kế hoạch chung](README.md). Bạn phản hồi giúp mình phần đã đồng ý, điểm cần sửa, mốc có thể thử chung và link PR hoặc tài liệu nếu có.
