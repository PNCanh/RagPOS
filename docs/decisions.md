# Quyết định kỹ thuật và nghiệp vụ (so với SRS SE214_Gr9 bản 2)

Tài liệu này ghi các điểm SRS để mở hoặc mâu thuẫn và cách nhóm đã chốt khi triển khai. Khi cập nhật SRS, dùng danh sách này làm nguồn.

## Kiến trúc

| Chủ đề | Quyết định | Lý do / ghi chú |
| --- | --- | --- |
| Số service | 9 backend: api-gateway, authentication, product, customer, inventory, order (Sales), payment, report, rag (KnowledgeGraph) | SRS chương 5 mô tả 8 database riêng; mỗi DB một service. |
| Số database | 8 DB như chương 5 (auth, product, customer, inventory, sales, payment, reporting, knowledge) | SRS 6.5 ghi "5 DB độc lập" là mâu thuẫn nội bộ; giữ theo chương 5 vì schema đã có. |
| Kho vector cho trợ lý luật | PostgreSQL + pgvector trong `knowledge_db`, graph nhẹ lưu bảng SQL (`legal_nodes.parent_id`, `legal_relations`) | Theo SRS 3.5 và 5.5. Neo4j đã bị gỡ khỏi repo. |
| Giao tiếp giữa service | REST đồng bộ (RestClient) cho yêu cầu nghiệp vụ; sự kiện `OrderCompleted`, `RefundSucceeded` qua bảng `outbox_events` của service phát và scheduler POST sang `/internal/events` của Report (`inbox_events` chống lặp). Không dùng message broker. | SRS 2.4.1 cho phép REST hoặc broker. Ít container hơn cho demo local. Có thể thay bộ gửi bằng RabbitMQ sau vì đích đã tách. |
| Xác thực giữa service | Header `X-Internal-Token` = `INTERNAL_AUTH_SECRET`, kèm `X-Tenant-Id`, `X-Actor-User-Id`, `X-Source-Service`. Đường `/internal/**` không đi qua gateway. | Thư viện `services/ragpos-common`. |
| Xác thực người dùng ở service khác Auth | Mỗi service tự xác minh JWT HS256 (chung `JWT_SECRET`, `JWT_ISSUER`) và đọc `permissions` trong token. Không gọi Auth mỗi request. | Phiên bị thu hồi vẫn hợp lệ đến khi access token hết hạn (TTL ngắn theo `security_policies`). Nợ kỹ thuật: thêm endpoint xác minh `sid` nếu cần thu hồi tức thời. |
| Idempotency | Mọi API tạo đơn, thanh toán, nhập/xuất kho nhận header `Idempotency-Key`; service lưu `operation_requests` (cùng key cùng nội dung → trả kết quả cũ, khác nội dung → 409). Biến động kho luôn tham chiếu `operation_id`. | SRS 5.3.10.1, 6.3. |
| Cổng thanh toán QR | Mock provider nội bộ sinh payload VietQR (EMVCo) và webhook có chữ ký HMAC; endpoint giả lập khách đã thanh toán chỉ bật khi `PAYMENT_MOCK_ENABLED=true`. Interface `PaymentProviderPort` để cắm VNPay/NAPAS sau. | SRS nhắc VietQR (1.1) và VNPay (6.4) nhưng chưa chốt nhà cung cấp. |
| LLM | Spring AI, API tương thích OpenAI (`LLM_BASE_URL`, `LLM_API_KEY`, `LLM_CHAT_MODEL`, `LLM_EMBEDDING_MODEL`). Không có key: tìm kiếm full-text và trả điều khoản + trích dẫn theo mẫu, không sinh văn bản. | Demo chạy được offline. |
| Đa chi nhánh | Không có trong MVP (SRS 2.4.2). Màn hình "Danh sách chi nhánh" đổi thành "Thông tin hộ kinh doanh". | |
| Chạy demo | `docker compose --env-file .env.local-db -f compose.local.yaml up -d --build --wait`; mỗi JVM giới hạn `-Xmx256m`. | SRS 2.3, 6.5. |

## Nghiệp vụ (các điểm SRS yêu cầu nhóm chốt)

| Điểm mở trong SRS | Quyết định |
| --- | --- |
| Trả hàng một phần (3.2.21.2, 3.4.15) | Có. `return_items` ghi số lượng yêu cầu/duyệt/nhận/hoàn theo từng dòng. |
| Phạm vi giảm giá (3.2.21.2) | Giảm giá toàn đơn theo % hoặc số tiền, giới hạn bởi `discount_policies` của tenant (Chủ hộ cấu hình). Phân bổ xuống dòng theo tỷ lệ `gross_line_amount`, làm tròn 2 chữ số, phần dư dồn vào dòng cuối để tổng dòng = tổng đơn. Không có khuyến mãi nhiều điều kiện. |
| Thanh toán chưa xác định khi hết hạn giữ hàng 10 phút (3.3.21) | Không giải phóng. Reservation đánh `requires_reconciliation = true`, Sales/Inventory đối chiếu định kỳ với Payment; chỉ giải phóng khi Payment xác nhận FAILED/EXPIRED hoặc chưa có giao dịch. |
| Thanh toán thành công sau khi đã giải phóng | Không xảy ra vì không giải phóng khi còn PENDING; nếu Payment báo SUCCEEDED mà reservation đã EXPIRED (lỗi vận hành), đơn vào `PAID_PENDING_STOCK` để Chủ hộ xử lý. |
| Quyền của Quản lý cửa hàng | Mặc định chỉ bán hàng, tiếp nhận trả, hỗ trợ nhân viên. Chủ hộ có thể cấp thêm `sales.order.cancel`, `sales.return.approve`, `report.view`, `report.export`, `sales.order.read.all`, `product.manage`, `customer.manage` qua `user_permissions`. Không bao giờ được `inventory.adjust.approve`. |
| Đơn vị số lượng (3.3.21) | Số lượng theo `quantity_scale` của sản phẩm (0–3 chữ số thập phân); hỗ trợ bán theo cân. Không đổi đơn vị sau khi đã có giao dịch. |
| Kiểm kê chồng nhau | Chỉ một yêu cầu điều chỉnh `PENDING` cho mỗi sản phẩm; yêu cầu sửa sai tạo bản mới với `supersedes_id`. Người duyệt phải khác người yêu cầu (ràng buộc DB). |
| Múi giờ, tuần, tiền tệ | `Asia/Ho_Chi_Minh` (mặc định tenant), tuần ISO bắt đầu thứ Hai, `VND`. |
| Sự kiện hoàn tiền | Payment phát `RefundSucceeded` (kèm dòng phân bổ do Sales cung cấp khi tạo refund). |
| Chu kỳ đối chiếu Report | 5 phút; mốc an toàn chỉ tiến khi đợt xử lý đầy đủ. |
| Hủy QR đang chờ | Payment không có trạng thái CANCELLED; hủy đơn khi QR còn PENDING chuyển giao dịch sang `EXPIRED`. |
| Thanh toán thất bại / QR hết hạn (FR-POS07) | Đơn giữ `AWAITING_PAYMENT` và giữ nguyên phiếu giữ hàng (không tự về DRAFT) để thu ngân chọn lại phương thức ngay; hết hạn giữ hàng thì Inventory giải phóng theo lịch, Sales báo `409 RESERVATION_EXPIRED` khi thu tiền và thu ngân bấm "Quay lại sửa" rồi xác nhận lại. Khi thu tiền mà phiếu giữ đã hết hạn nhưng tiền đã vào, Sales tự giữ lại rồi trừ kho; thiếu hàng lúc đó → `PAID_PENDING_STOCK`. |
| Sự kiện bán hàng | Sales phát `OrderCompleted` (schema 1, aggregate `Order`) trong cùng transaction với việc chuyển `COMPLETED`; payload gồm tenant, đơn, tổng tiền, `paymentId`, `stockOperationId` và các dòng (snapshot tên/SKU/đơn vị, số lượng, thành tiền). |
| Hủy đơn (FR-POS10) | Chỉ `DRAFT` và `AWAITING_PAYMENT` chưa thu tiền; cần quyền `sales.order.cancel` và lý do. QR đang `PENDING` bị hủy (`expire`) trước, rồi giải phóng giữ hàng, đơn sang `CANCELLED` (giữ lịch sử, không xóa). Đơn đã thu tiền → `409 ORDER_PAID`, phải đi luồng trả hàng. Người có `sales.order.read.own` chỉ hủy và tra cứu được đơn của mình; `read.all` thấy toàn hộ và lọc được theo thu ngân. |
| Trả hàng (FR-POS11) | Trạng thái yêu cầu: `REQUESTED` → `APPROVED` (đã duyệt, chờ tiền về) → `PROCESSING` (tiền đã hoàn, chờ kho nhận hàng) → `COMPLETED` (đủ cả hai); `REJECTED` giải phóng số lượng. Hai nhánh tiền (`refundStatus`) và hàng (`stockReturnStatus`) độc lập, nhánh nào xong trước cũng được. Tiền hoàn theo tỷ lệ `line_total_amount` (sau phân bổ giảm giá), làm tròn 2 số; dòng giảm 100% hoàn 0 đồng và coi như đã hoàn. Duyệt gọi Payment refund trong cùng request (tiền mặt và QR mô phỏng hoàn ngay → `SUCCEEDED`); Payment lỗi thì duyệt thất bại, yêu cầu vẫn `REQUESTED` để duyệt lại (refund khóa theo `returnId` nên không hoàn hai lần). Đơn: `RETURN_PROCESSING` khi còn yêu cầu đang mở; hết yêu cầu mở thì `RETURNED` nếu mọi dòng đã trả đủ (theo số duyệt của các yêu cầu `COMPLETED`), `PARTIALLY_RETURNED` nếu có dòng đã trả, không thì về `COMPLETED`. Người duyệt không bị buộc khác người tạo (khác điều chỉnh kho), vì hộ nhỏ thường chỉ có một quản lý. |
| Nhận hàng trả về kho (FR-INV10) | Phiếu nhận hàng (`return_receipts`) đi `DRAFT` → `CONFIRMED` trong hai bước nhưng web gọi liền nhau (đếm hàng rồi xác nhận). Kho đếm theo từng dòng của yêu cầu trả: `sellableQuantity` nhập lại tồn bằng một giao dịch `RETURN_IN` (qua `operation_requests`, mỗi `receipt_item` một dòng, nối về `SALE_OUT` gốc), `damagedQuantity` chỉ được ghi nhận kèm `conditionNote`, không cộng vào `S`. Tổng nhận (kể cả hỏng) mỗi dòng ≤ `approvedQuantity − receivedQuantity` mà Sales trả về, có tính các phiếu `DRAFT` chưa xác nhận. Khi xác nhận, Inventory ghi kho trước rồi gọi Sales `stock-received` **cuối cùng trong cùng transaction**: Sales từ chối hay không phản hồi thì kho không đổi (`503`), xác nhận lại sau được; Sales nhận số cộng dồn nên gọi lại không sai lệch. Khoảng hở duy nhất là Inventory sập giữa lúc Sales đã ghi và lúc commit; chấp nhận cho MVP, xử lý bằng đối chiếu tay. |
| Nhận dữ liệu báo cáo (FR-REP01, FR-REP02, FR-REP06) | Report không dùng JPA: toàn bộ ghi/đọc qua `JdbcTemplate` vì bảng tổng hợp có khóa tổ hợp và cột `GENERATED`. Mỗi sự kiện được ghi vào `inbox_events` trong transaction riêng trước khi áp dụng, nên lỗi khi áp dụng không làm mất sự kiện; áp dụng (fact + `daily_revenue` + `daily_product_revenue` + `data_version` của tenant) chạy trong một transaction. Doanh thu tính vào ngày `completedAt`, hoàn tiền vào ngày `refundedAt` (theo múi giờ tenant), không sửa ngày bán cũ; `net_amount` có thể âm. Hoàn tiền chỉ được áp dụng khi tổng hoàn lũy kế ≤ tổng đơn, dòng hoàn phải trỏ tới dòng bán đã có; phần không phân bổ theo dòng nằm ở `unallocated_amount`. Đối chiếu chỉ chạy cho tenant Report đã biết (có ít nhất một sự kiện); tenant chưa từng có sự kiện sẽ được biết ngay khi relay gửi được sự kiện đầu tiên (relay thử lại vô hạn). Endpoint inbox luôn trả 200 sau khi ghi để relay không lặp mãi trên payload lỗi; trạng thái xử lý nằm trong inbox. |
| Tài khoản Chủ hộ mỗi tenant | Một OWNER cho mỗi tenant (unique index có điều kiện). |

## Nợ kỹ thuật đã biết

- Auth service tự cài kiểm tra quyền trong use case, chưa dùng `ragpos-common`.
- Thu hồi phiên không tức thời ở các service ngoài Auth (xem trên).
- Dữ liệu luật trong `rag-service` là bộ demo trích từ văn bản công khai; nhóm cần rà soát trước khi trình bày.
