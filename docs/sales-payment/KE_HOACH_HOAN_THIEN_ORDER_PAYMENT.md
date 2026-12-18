# Kế hoạch hoàn thiện Order và Payment

Mốc đánh giá là `main` tại `0d255aa`, ngày 18/12/2026. Phạm vi là backend Order, Payment và hỗ trợ tích hợp POS cho đồ án. QR dùng mock hiện có. Kế hoạch chưa tính tích hợp ngân hàng thật hay thời gian chờ nhóm khác.

**Đích nghiệm thu** là bán cùng một sản phẩm bằng tiền mặt và QR trên hai đơn khác nhau, tải lại trang vẫn xem được hóa đơn, trả một phần và đối chiếu đúng số tiền, tồn kho, báo cáo. Gửi lại yêu cầu sau mất mạng không tạo giao dịch lần hai.

## Kết quả kiểm tra ngày 18/12/2026

| Phạm vi | Kết quả |
| --- | --- |
| Backend | 278 test qua, không bỏ qua. Order 92, Payment 46, Inventory 103, ragpos-common 28, Report 9. |
| Web | 41 test Vitest và 34 test Node qua. Lint và bản build production qua. |
| Gateway | `scripts/e2e_flow.py` qua 38/38 bước. Bước 4.3 nhận 409 PAYMENT_PENDING rồi thanh toán tiền mặt thành công với cùng khóa sau khi hủy QR. |
| Smoke | `scripts/e2e-smoke.mjs` qua các bước nghiệp vụ, bỏ qua RAG. Dùng tám service Java trên loopback và PostgreSQL 17 tạm. Chưa chạy Docker Compose. |
| Proxy Next.js | Chỉ dùng cookie đăng nhập. Tạo sản phẩm 25.000đ, nhập 10, bán tiền mặt 2, QR mô phỏng 1, trả lại 1. Gửi lặp lệnh thu tiền mặt và nhận hàng trả. Tồn cuối 8, giữ 0, doanh thu thuần tăng 50.000đ. Chưa thao tác trực tiếp trên trình duyệt hoặc kiểm tra bản in. |

Khi triển khai, cập nhật Order trước hoặc cùng lúc với Inventory. Inventory chỉ xét hết hạn giữ hàng QR khi Order xác nhận không có thanh toán. Order cũ có thể kết luận quá sớm nếu chỉ dựa vào giờ hết hạn QR. Tên service được kiểm tra cùng token nội bộ dùng chung, chưa có khóa riêng cho từng service. Cần kiểm tra riêng lần Report đọc lại hai nguồn dữ liệu khi mất sự kiện.

## Xử lý ngoại lệ tại quầy

- Khi chưa biết tiền mặt đã thu hay chưa, mở lại đơn và dùng **Kiểm tra và hoàn tất đơn tiền mặt**. Không tạo đơn thay thế khi kết quả còn chưa rõ.
- Nếu nhập hàng trả bị mất phản hồi, giữ nguyên phiếu và gửi lại đúng số lượng, cách phân loại và khóa cũ. Nếu Order đã ghi nhận nhưng kho chưa có phiếu, kho chỉ chấp nhận phần chênh lệch chính xác. Khi số liệu lệch, dừng và đối chiếu sổ kho trước khi tiếp tục.
- Với phiếu đã duyệt có trạng thái hoàn tiền thất bại, người có quyền `sales.return.approve` kiểm tra giao dịch gốc, số tiền và loại tiền. Sau khi xử lý nguyên nhân, bấm **Thử lại hoàn tiền** trên phiếu cũ. Đối chiếu mã hoàn tiền và doanh thu. Nếu vẫn lỗi, ghi mã lỗi để người phụ trách Payment xử lý. Không tự hủy phiếu đã duyệt hoặc tạo phiếu mới.

### Đối soát QR đến muộn (F7)

1. Ghi mã hộ, mã đơn, mã giao dịch, số tiền và thời điểm khách báo đã chuyển. Tạm dừng thu thêm. Kiểm tra trạng thái đơn, biên nhận và giao dịch trên hệ thống thanh toán.
2. Người vận hành có quyền đọc `payment_db` đặt hai biến psql `tenant_id`, `order_id` theo đúng giao dịch rồi chạy truy vấn sau.

```sql
SELECT n.received_at, n.notification_id, n.error_message,
       p.order_id, p.payment_id, p.status, p.amount, p.currency
FROM payment_notifications n
JOIN payments p ON p.tenant_id = n.tenant_id AND p.payment_id = n.payment_id
WHERE n.tenant_id = :'tenant_id'::uuid
  AND p.order_id = :'order_id'::uuid
  AND n.verified AND n.notification_type = 'PAYMENT_RESULT'
  AND n.processing_status = 'REJECTED'
ORDER BY n.received_at DESC;
```

3. Đối chiếu các thông báo bị từ chối với trạng thái thực của nhà cung cấp. Kiểm tra `operation_requests` của `sales_db` theo đúng hộ và mã đơn, đặc biệt các lần QR có trạng thái `NEEDS_RECONCILIATION`. Nếu chưa có bằng chứng thu thành công, tiếp tục giữ hồ sơ đối soát.
4. Nếu có tiền đã nhận nhưng đơn đã đóng hoặc đã có giao dịch khác, chuyển người phụ trách thanh toán xác minh và xử lý theo quy trình hoàn tiền được nhóm duyệt. Không tự chuyển đơn sang hoàn tất hoặc sửa tồn bằng SQL. Lưu mã xử lý và kiểm tra lại cả tiền, kho và báo cáo. QR hiện là mô phỏng.

## Bắt đầu ngay

- [ ] Gửi frontend danh sách API bên dưới và thống nhất người nối màn hình bán hàng, hóa đơn. Dùng tài khoản đã duyệt để kiểm thử độc lập trong lúc trang Admin còn dùng dữ liệu mẫu.
- [ ] Hẹn Inventory chốt cách hết hạn giữ hàng và phục hồi nhận hàng trả. Hẹn người phụ trách ragpos-common và Report chốt danh tính service được phép đọc dữ liệu hoàn tiền. Không đợi các thay đổi này mới bắt đầu PR 2.
- [x] Dùng [review cũ](../handoff/swagger-merge/19-review.md) làm danh sách ca cần kiểm tra lại. F2 đã có `FindOrder.Item.orderItemId`. API thử lại hoàn tiền cũng đã có. Không tạo thêm endpoint trùng chức năng.

## Thứ tự thực hiện

### PR 1 · P0 · Bảo vệ dữ liệu hoàn tiền · 0,5–1 ngày

- [ ] Viết test cho `InternalRefundController.succeeded`. Thiếu danh tính nội bộ, JWT người dùng hoặc service không được phép đều không được đọc dữ liệu. Report hợp lệ vẫn đọc được đúng các trang.
- [x] Kiểm tra danh tính và quyền tại controller theo quy ước xác thực nội bộ hiện có. Phối hợp sửa bộ lọc chung F1 để đường dẫn được xử lý nhất quán. Kiểm tra cả feed đơn hoàn tất bên Order.
- [ ] Nghiệm thu bằng test từ chối truy cập và một lần Report đối soát thành công. Không đóng F1 toàn hệ thống chỉ dựa vào test Payment.

### PR 2 · P0 · Chuyển QR sang tiền mặt · 1 ngày

- [x] Tái hiện F4 trong `QrCheckoutIntegrationTests` hoặc `OrderLoopIntegrationTests`. Mở QR, bấm trả tiền mặt khi QR đang chờ, hủy QR, thử lại tiền mặt với cùng khóa. Thử thêm nhánh mở QR mới sau khi hủy.
- [x] Trong `CashCheckoutPersistence`, kiểm tra QR đang chờ dưới khóa đơn trước khi ghi thao tác cash mới. Giữ đường phục hồi cho thao tác đã tồn tại. Trong `PaymentHttpClient`, phân biệt từ chối rõ ràng `PAYMENT_PENDING` với timeout chưa biết kết quả. Không để thao tác cash bị kẹt khi Payment đã từ chối.
- [ ] Nghiệm thu khi Order trả 409 `PAYMENT_PENDING`, không còn cash treo do lần bị từ chối, sau khi hủy QR có thể thanh toán lại. Khi cash và QR đến đồng thời chỉ một lần thu thành công. Timeout phải tra cứu lại trước khi thử thu.
- [x] Siết bước 4.3 của [e2e_flow.py](../../scripts/e2e_flow.py) chỉ nhận 409 cho xung đột này. Hiện script chấp nhận cả 503.

### PR 3 · P0 · Hết hạn QR và xử lý tiền đến muộn · 1–1,5 ngày

- [ ] Kiểm tra `QrCheckout`, `QrCheckoutPersistence`, `QrPayments` và `JdbcReservationStore.findExpiryCandidates`. Viết test F3 cho QR thất bại, hết hạn, hủy và khách bỏ dở. Phân biệt hủy QR để đổi phương thức với hủy cả đơn.
- [ ] Chốt với Inventory cách bỏ bảo đảm giữ hàng của lần QR đã kết thúc. Chỉ cho phép trả tồn khi đơn bị hủy hoặc hết hạn giữ hàng và đã xác minh không còn giao dịch đang thu hay đã thu. Bảo vệ lần QR mới nếu thông báo của lần cũ đến muộn. Khi chưa rõ kết quả, giữ hàng để đối soát.
- [ ] Nghiệm thu khi đơn bỏ dở hết hạn trả đúng lượng hàng và mở lại được kiểm kê. QR thành công sát hạn vẫn chỉ xuất kho một lần. Mất phản hồi từ kho sau thu tiền phải phục hồi được mà không thu lại.
- [x] Với F7, ghi quy trình tra cứu giao dịch đến muộn theo tenant, mã đơn, mã payment và trạng thái đối soát. Không tự ghi nhận lần thu thứ hai. Chỉ thêm màn hình hoặc API quản trị nếu nhóm chốt phạm vi.

### PR 4 · P1 · Trả hàng và hoàn tiền · 1 ngày

- [ ] Dùng `orderItemId` lấy từ chi tiết đơn. Thử trả từng phần nhiều lần, trả quá số lượng, làm tròn tiền giảm giá và gửi trùng yêu cầu duyệt. Tổng hoàn không vượt tiền đã thu.
- [x] Với F6, kiểm tra `ManageReturns`, `ReturnPersistence` và `POST /api/returns/{returnId}/refund/retry`. Phân biệt mất phản hồi với từ chối dứt khoát. Thử lại cùng nghiệp vụ không được tạo thêm refund. Ghi cách xử lý khi lỗi cần người có quyền can thiệp. Chốt với nhóm trước khi thêm chức năng hủy phiếu đã duyệt.
- [x] Với F5, mô phỏng Order đã ghi nhận hàng trả nhưng Inventory bị timeout và rollback. Inventory phụ trách sửa phiếu nhập, Order kiểm tra callback lặp không cộng trùng. Nghiệm thu khi tồn thực, số đã nhận trên phiếu và số hoàn khớp sau phục hồi.

### PR 5 · P0 để demo · Tích hợp và nghiệm thu · 1–1,5 ngày

Frontend có thể bắt đầu từ ngày đầu. Người phụ trách Order và Payment cung cấp request, response, mã lỗi và dữ liệu mẫu lấy từ [smoke test](../../scripts/e2e-smoke.mjs). Frontend thay dữ liệu mẫu trong [bán hàng](../../web/features/sales/screen.tsx) và [hóa đơn](../../web/features/invoices/screens.tsx).

| Thao tác | API chính | Tiêu chí |
| --- | --- | --- |
| Tạo giỏ, sửa dòng, gắn khách | `POST /api/orders`, dưới đơn có `/items`, `/customer`, `/items/{productId}/discount` | Dùng giá, giảm giá và tổng tiền do server tính |
| Xác nhận hoặc hủy đơn | `POST /api/orders/{orderId}/confirm`, `/cancel` | Thiếu hàng thì không thu tiền, hủy hợp lệ trả tồn một lần |
| Thu tiền mặt | `POST /api/orders/{orderId}/payments/cash`, `/payments/cash/recover` | Khi mất mạng không bấm thu mới, tra cứu và phục hồi giao dịch cũ |
| QR | `POST /api/orders/{orderId}/payments/qr`, `/payments/qr/cancel`, `GET /api/orders/{orderId}/payment-status` | Chỉ báo thành công khi server xác nhận, khóa nút cash lúc QR chờ |
| Hóa đơn và trả hàng | `GET /api/orders`, `GET /api/orders/{orderId}`, `GET /api/orders/{orderId}/receipt`, `POST /api/returns` | Tải lại vẫn thấy đơn trong phạm vi quyền, tạo phiếu trả từ dòng đã bán |

## Điều kiện đóng việc

- [x] Chạy Maven với PostgreSQL test riêng, đặt `SALES_TEST_JDBC_URL` và `PAYMENT_TEST_JDBC_URL`. Mốc cũ là 91 test Order và 45 test Payment qua, không bỏ qua. Chạy thêm test mới cho các lỗi trên.
- [x] Chạy hai script E2E trên môi trường test cô lập theo [README](../../README.md), có QR mock. Ghi mã đơn và kết quả đối chiếu. Kiểm tra bước bị bỏ qua. Script qua Gateway chưa chứng minh giao diện đã nối đúng.
- [ ] Demo trên web với tồn đầu 10, giá 25.000 đ, không giảm giá. Bán 2 bằng tiền mặt và 1 bằng QR, tồn còn 7, doanh thu 75.000 đ. Cùng ngày trả 1 hàng bán lại được, hoàn 25.000 đ và nhập lại kho. Tồn cuối 8, lượng giữ còn 0, doanh thu thuần 50.000 đ sau khi Report đồng bộ.
- [ ] Tải lại trang, gửi lại yêu cầu cùng khóa và đối chiếu không phát sinh thêm hóa đơn, thu tiền, hoàn tiền, xuất nhập kho hay doanh thu. Xác minh tài khoản khác hộ không xem được đơn.
- [ ] Đính kèm kết quả test, bằng chứng demo đã ẩn dữ liệu nhạy cảm và danh sách vấn đề còn mở vào PR. Tách trạng thái hoàn thành backend và hoàn thành tích hợp web.
