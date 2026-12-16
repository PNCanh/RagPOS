# Kế hoạch Order/POS và Payment của Nam

**Nam phụ trách Order/POS và Payment. Ưu tiên hiện tại là [triển khai Payment tiền mặt](PAYMENT_MVP.md).** Các đề xuất về mốc bàn giao, QR và hoàn tiền cần thống nhất với nhóm.

Đã có [bộ demo Order](../order-demo/README.md) để kiểm tra tạo, tra cứu và hủy đơn nháp độc lập trong lúc xây dựng Payment.

**Mục tiêu demo đầu tiên** là bán được một đơn tiền mặt trên giao diện, xuất kho một lần, xem được biên nhận và đối chiếu số tiền với báo cáo. Có thể nghiệm thu riêng phần thu tiền trong khi chờ giao diện hoặc báo cáo.

## Việc cần chốt ngay

| Trao đổi với | Cần nhận từ bạn | Nam sẽ bàn giao |
| --- | --- | --- |
| [Lương – DB và Report](LUONG_DB_REPORT.md) | DB thử, cách chuyển sự kiện và kiểm tra doanh thu | Dữ liệu mẫu, sự kiện bán và hoàn tiền |
| [Thịnh – Frontend](THINH_FE.md) | Cách chuyển phiên đăng nhập, màn hình thu tiền | API, trạng thái và ca thử lại |
| [Tuấn – Inventory](TUAN_INVENTORY.md) | Cam kết giữ hàng, xuất kho và đầu mối Catalog | Dữ liệu đơn, mã thao tác và test liên dịch vụ |
| [Vĩ – Auth](VI_AUTH.md) | Quyền thu, hoàn và cách xác thực nội bộ | Danh sách thao tác và người thực hiện |
| [Cảnh – RAG, docs và ops](CANH_OPS.md) | Cách chạy local, cấu hình chung và tài liệu demo | Module, biến cấu hình và kiểm tra sẵn sàng |

**Quyết định đã chốt cho MVP** gồm nhập tiền khách thực đưa, lưu giao dịch 0 đồng và dùng khóa Bearer nội bộ giữa Order và Payment. Người sở hữu Product Catalog, quyền hoàn tiền và QR còn chờ nhóm. Xem [hợp đồng tích hợp](HOP_DONG.md).

## Điểm xuất phát

Đối chiếu PR #18, commit merge `5540857`. [Order Service](../../services/order-service/) đã có tạo, sửa, lọc đơn, giữ hàng, điều phối thu tiền, xử lý thử lại và ghi sự kiện. Gateway đã chuyển tiếp `/api/orders`. Xem [API hiện có](../SALES_POS_INTEGRATION.md).

Đã có [schema Payment](../../infra/postgres/sql/06_payment.sql), [bootstrap PostgreSQL](../../infra/postgres/bootstrap.psql), module Payment và adapter HTTP phía Order. Product, Inventory và đường chuyển sự kiện tới Report vẫn cần tích hợp. Kết quả MVP và cách chạy được ghi trong [kế hoạch Payment](PAYMENT_MVP.md).

## Kế hoạch triển khai của Nam

| Mốc | Việc Nam thực hiện | Điều kiện qua mốc |
| --- | --- | --- |
| M0 · Chốt giao tiếp | Đối chiếu main, chạy test nền, gửi từng file phối hợp. Chốt [luồng thu và hủy](HOP_DONG.md) | Ghi người nhận, quyết định và ví dụ request/response. Tách rõ phần còn dùng mock |
| M1 · Payment độc lập | Tạo `services/payment-service` theo Spring Boot, Java 21, Maven. Kết nối riêng payment_db, triển khai thu tiền mặt, lưu kết quả theo operationId và chặn thu khi hủy | PostgreSQL thật chứng minh một đơn chỉ được thu một lần, kể cả khi gọi đồng thời hoặc khởi động lại |
| M2 · Kết nối Sales | Truyền người thu từ Order, hiện thực adapter Payment. Kết nối Catalog và Inventory khi có API. Xử lý timeout, giao dịch chưa rõ kết quả và xuất kho lại | Gọi Sales qua Gateway, có paymentId thật, thử lại sau mất phản hồi vẫn chỉ thu và xuất một lần |
| M3 · Demo cùng nhóm | Thử UI cùng Thịnh, quyền cùng Vĩ, tồn cùng Tuấn, chạy Compose cùng Cảnh. Nam gửi OrderCompleted để Lương đối chiếu | Một đơn từ UI đến biên nhận. Gửi lại sự kiện vẫn chỉ tăng doanh thu một lần |
| M4 · Trả hàng và hoàn tiền | Chốt phạm vi trả hàng với nhóm. Nam triển khai phần Sales và Payment, phân bổ hoàn theo dòng, phối hợp nhập lại kho và trừ doanh thu | Hoàn một phần, hoàn hết, thử lại cùng returnId, chặn vượt số đã thu. Hoàn tiền không cho phép thu lại đơn cũ |
| M5 · QR nếu nhóm chọn | Chốt nhà cung cấp, sandbox, hết hạn, xác minh thông báo, đối soát và xử lý thông báo trùng hoặc đến muộn | Dùng sandbox chứng minh cùng giao dịch chỉ xác nhận một lần. Không xác nhận chỉ dựa vào màn hình chuyển hướng |

Trong khi chờ Catalog và Inventory, Nam có thể làm M1 và kiểm thử hợp đồng M2 bằng stub trong test. Chỉ ghi nhận hoàn thành tích hợp khi chạy với dịch vụ thật. Nếu M3 còn thiếu Report, ghi riêng kết quả bán hàng và phần đối soát còn chờ.

## Kiểm tra trước mỗi lần merge

- [ ] Mỗi PR ghi phạm vi, thay đổi API/DB, kết quả thực chạy và các kết nối còn giả lập.
- [ ] Chạy `./mvnw.cmd -B verify` tại từng module Order, Gateway và Payment khi có. Đặt `SALES_TEST_JDBC_URL` trỏ PostgreSQL thử riêng cho Order. Kiểm tra số test bị bỏ qua.
- [ ] Dùng dữ liệu thử trong [hợp đồng](HOP_DONG.md). Ghi lại orderId, operationId, paymentId, stockOperationId và ID sự kiện để đối chiếu. Không đính kèm token.
- [ ] Cập nhật bảng nhóm. Mục 2, 3, 4, 6, 15 thuộc luồng Sales và FE. Mục 17 chia phần phát sự kiện và lập báo cáo. Đề xuất thêm task riêng “Thu tiền mặt”, “Hủy và thử lại thanh toán”, “Hoàn tiền” và “QR” nếu được chọn. Đối chiếu mục 7, 8, 19 khi chốt trả hàng.
