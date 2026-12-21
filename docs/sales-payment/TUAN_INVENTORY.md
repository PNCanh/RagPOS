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

## Phản hồi Product và Inventory · 18/12/2026

Phạm vi là nhánh feat/inventory-reservations. Các ví dụ độc lập dùng UUID giả, thời gian UTC và số JSON. Các trường bắt buộc trừ khi ghi tùy chọn. Đã thử với mock và PostgreSQL cô lập. Chưa xác minh bằng Order hoặc Payment thật.

### Đợt 17 · Chuyển đổi từ main 9a55133

Đã hợp nhất base f7bd164. Một JdbcReservationStore ghi S/R và ledger. ReservationExpiryScheduler gọi ReconcileReservations. GET payment-state chỉ có giá trị tham khảo, không quyết định nhả. Cần nâng cấp client Order trước rollout. Writer cũ không ghi trạng thái giá nên không chạy được cùng constraint 005. Tạm ngừng ghi, xử lý hết ACTIVE cũ bằng quy trình đối soát có bằng chứng, kiểm tra preflight, áp dụng 005 và chuyển đồng bộ các writer. Không chạy song song writer 004 với 005.

#### API dùng ragpos-common

Base `/internal/inventory/reservations`. X-Internal-Token dùng INTERNAL_AUTH_SECRET theo cấu hình chung hiện hành. X-Tenant-Id là UUID bắt buộc, X-Source-Service là order-service hoặc payment-service, X-Actor-User-Id tùy chọn. Token dùng chung không chứng minh độc lập danh tính từng caller. Chỉ dùng trong mạng nội bộ tin cậy, chờ nhóm thống nhất credential riêng cho các caller cũ. Không gửi đồng thời hai cơ chế. Gửi cả hai bị từ chối (401). Token đơn đi qua ragpos-common. Với credential riêng trên reservation, tenantId trong body hoặc query bắt buộc. Nếu gửi X-Tenant-Id hoặc X-Source-Service, chúng phải khớp tenantId và service đã xác thực (403 nếu lệch).

| Method và suffix | Caller và kết quả | So với client main |
|---|---|---|
| POST base | Order gửi Idempotency-Key UUID và orderId, lines. 201 ReservationView | Bổ sung unitCode, quantityScale, expectedUnitPrice. Thiếu trả 400 PRICE_EVIDENCE_REQUIRED. expectedProductVersion tùy chọn |
| GET /{id} | Order hoặc Payment, 200 ReservationView có status, guaranteed, expiresAt, requiresReconciliation và lines | Đọc theo tenant và ID, không dùng GET làm khóa thu |
| POST /{id}/guarantee | Order cho QR hoặc Payment cho tiền mặt. 200 ReservationView, 404/409 khi không đủ điều kiện | Giữ body orderId và operationId |
| POST /{id}/release | Order gửi reason, reasonCode, orderId, requestKey, paymentClosedVerified=true | Chỉ reason trả 409 PAYMENT_NOT_CLOSED. Guaranteed phải qua đối soát đóng thu |
| POST /{id}/commit | Order gửi cùng operationId, paymentId, paidAt, items và orderId như issue. Tenant lấy từ header | Chỉ orderId trả 400 PAYMENT_PROOF_REQUIRED. 200 trả reservationId, orderId, stockOperationId, lines với transactionId |

Ví dụ reserve và guarantee kế tiếp, mỗi body là một request riêng.

```json
{"orderId":"00000000-0000-4000-8000-000000000079","lines":[{"orderItemId":"00000000-0000-4000-8000-000000000076","productId":"00000000-0000-4000-8000-000000000080","quantity":2,"unitCode":"chai","quantityScale":0,"expectedUnitPrice":25000}]}
```

```json
{"orderId":"00000000-0000-4000-8000-000000000079","operationId":"00000000-0000-4000-8000-000000000087"}
```

Guarantee khóa dòng và chỉ cấp cho ACTIVE + VERIFIED còn hạn, chưa đối soát. Không đổi expiresAt. Một bản ghi GUARANTEE_RESERVATION cho mỗi tenant/reservation. Cash có thể thay QR, QR không hạ bảo vệ cash. Đây là bảo vệ hàng, Payment vẫn phải chống thu trùng và điều phối đổi phương thức. Sau hạn không cấp mới. UNKNOWN/PROCESSING và PAID đều không nhả. Nếu chưa bật close, guaranteed chưa xuất sẽ tiếp tục giữ hàng, kể cả khi Order yêu cầu hủy. Không rollout cho đến khi có đường đóng thu an toàn được kiểm chứng.

Lỗi ragpos-common dùng errorCode. Thiếu tồn và kiểm kê lần lượt là INSUFFICIENT_STOCK và COUNT_LOCKED. Với PRICE_CHANGED_BEFORE_RESERVE có thêm lineErrors và currentSellingPrice nếu Product có giá. Order main hiện chỉ nhận diện hai lỗi từ chối tồn và kiểm kê, cần bổ sung xử lý giá. Giữ HALF_UP nguyên VND theo spec, chưa chốt đề xuất hai chữ số.

#### API dùng credential riêng

Các ví dụ dưới đây dùng X-Internal-Service-Credential. Inventory phân quyền từ map credential, tenant từ body/query phải do caller xác thực. Không gửi X-Internal-Token cho nhóm này.

### Endpoint đã triển khai

| Method và đường dẫn | Đầu vào và kết quả | Mức kiểm tra |
|---|---|---|
| GET /internal/products/{productId}?tenantId=T | ProductSnapshot | Product controller |
| GET /internal/products/lookup?tenantId=T&activeOnly=true | q, barcode, limit tùy chọn, mặc định 50. Mảng snapshot | Product controller, Order main gọi |
| GET /internal/products/catalog?tenantId=T&activeOnly=true | q, afterProductId, size tùy chọn, mặc định 200. Trang bên dưới | Product |
| POST /internal/products/batch-lookup | Batch → map productId sang snapshot | Product, mock client |
| POST /internal/inventory/products/count-status | Batch tối đa 500 → items | Inventory, Order main gọi |
| POST /internal/inventory/reservations | Reserve → 200 ReservationResult | MockMvc và PostgreSQL |
| GET /internal/inventory/reservations/by-order/{orderId}?tenantId=T | 200 thông tin giữ, 404 nếu không tìm thấy | Inventory |
| POST /internal/inventory/reservations/{id}/release | 200 ReleaseResult | Inventory |
| POST /internal/inventory/reservations/{id}/issue | 200 IssueResponse | Inventory |
| POST /internal/inventory/reservations/{id}/late-payment-alert | 202 alertId | Inventory |
| GET /internal/inventory/operations/{operationType}/{requestKey}?tenantId=T | Tra RESERVE_ORDER, ISSUE_ORDER hoặc RELEASE_RESERVATION | Inventory |

T là tenantId UUID, id là reservationId. Product yêu cầu Order truyền activeOnly=true khi lookup/catalog. Order main dùng GET theo ID và lookup. Batch dùng chung dạng sau.

```json
{"tenantId":"00000000-0000-4000-8000-000000000084","productIds":["00000000-0000-4000-8000-000000000080"]}
```
```json
{"items":[{"productId":"00000000-0000-4000-8000-000000000080","tenantId":"00000000-0000-4000-8000-000000000084","sku":"SP01","barcode":null,"productName":"Trà","unitCode":"chai","quantityScale":0,"sellingPrice":25000,"currency":"VND","status":"ACTIVE","version":3,"priceUpdatedAt":"2026-12-18T08:00:00Z"}],"nextAfterProductId":null,"hasMore":false}
```
```json
{"tenantId":"00000000-0000-4000-8000-000000000084","items":[{"productId":"00000000-0000-4000-8000-000000000080","isBeingCounted":true,"countSessionExpiresAt":"2026-12-18T09:05:00Z","hasPendingNegativeAdjustment":true}]}
```

Count-status không có serverNow hay expiresAt riêng. POS giữ dòng nháp, chặn xác nhận khi isBeingCounted và đọc lại sau hạn. Pending giảm chỉ cảnh báo. A = S − R, S ≥ R ≥ 0. Phải kiểm tra lại khi giữ.

### Reserve và P15

```json
{"tenantId":"00000000-0000-4000-8000-000000000084","orderId":"00000000-0000-4000-8000-000000000079","operationId":"00000000-0000-4000-8000-000000000065","items":[{"orderItemId":"00000000-0000-4000-8000-000000000076","productId":"00000000-0000-4000-8000-000000000080","quantity":2,"unitCode":"chai","quantityScale":0,"expectedUnitPrice":25000,"expectedProductVersion":3}]}
```
```json
{"reservationId":"00000000-0000-4000-8000-000000000082","orderId":"00000000-0000-4000-8000-000000000079","status":"ACTIVE","priceVerificationStatus":"VERIFIED","expiresAt":"2026-12-18T09:10:00Z","items":[{"reservationItemId":"00000000-0000-4000-8000-000000000073","orderItemId":"00000000-0000-4000-8000-000000000076","productId":"00000000-0000-4000-8000-000000000080","quantity":2}]}
```

1–200 dòng, duy nhất theo cả productId và orderItemId. Số lượng dương, NUMERIC(18,3), scale nguyên 0 hoặc 3 theo unitCode. Giá VND nguyên, gửi đúng sellingPrice. Khuyến khích Order gửi expectedProductVersion (Long). DTO cho phép null, khi đó bỏ qua so sánh version. Khi có version, đổi version dù giá giữ nguyên vẫn yêu cầu xác nhận lại. Inventory kiểm tra trước giữ và sau ghi toàn đơn. Sai trước giữ thì không tăng R. Sai lúc post-check thì bù toàn bộ R. Order hiển thị giá hiện tại, xin xác nhận lại và dùng operationId mới. Giá chốt thành công được Order lưu theo dòng, cập nhật Product sau đó không định giá lại.

```json
{"code":"PRICE_CHANGED_BEFORE_RESERVE","rejectionClass":"DEFINITIVE_BUSINESS_REJECTION","message":"Giá đã đổi","fieldErrors":{},"lineErrors":[{"lineIndex":0,"orderItemId":"00000000-0000-4000-8000-000000000076","productId":"00000000-0000-4000-8000-000000000080","code":"PRICE_CHANGED_BEFORE_RESERVE","message":"Xác nhận lại giá","requestedQuantity":2,"currentSellingPrice":26000,"currentProductStatus":"ACTIVE"}],"timestamp":"2026-12-18T09:00:00Z"}
```

Chỉ bắt đầu thu với ACTIVE + VERIFIED còn hạn và có guarantee đã thống nhất. PENDING_POST_CHECK hoặc timeout thì đọc by-order, retry cùng khóa. By-order bổ sung requiresReconciliation, committedAt, releasedAt, releaseReasonCode, releaseReason (các mốc và lý do có thể null). Scheduler thử lại sau 15 s, có thể nhả pending chưa đủ điều kiện thu sau 30 s hoặc khi hết hạn. Không áp dụng cách dọn pending cho VERIFIED. Lỗi RESERVATION_EXPIRED_DURING_VERIFICATION yêu cầu giữ mới.

### Release, issue và late-payment-alert

Release chỉ sau khi Order đã xác minh chưa thu và khóa thu. requestKey chuỗi trim 1–128, reasonDetail trim 1–500, actorUserId UUID tùy chọn. Mã phía POS dùng CUSTOMER_CHANGED_MIND, EDIT_ORDER_ITEMS, CANNOT_PAY, CASHIER_MISTAKE hoặc OTHER. Không gửi mã hệ thống.

```json
{"tenantId":"00000000-0000-4000-8000-000000000084","orderId":"00000000-0000-4000-8000-000000000079","requestKey":"cancel-01","paymentClosedVerified":true,"reasonCode":"CUSTOMER_CHANGED_MIND","reasonDetail":"Khách hủy","actorUserId":"00000000-0000-4000-8000-000000000085"}
```
```json
{"reservationId":"00000000-0000-4000-8000-000000000082","status":"RELEASED","releasedAt":"2026-12-18T09:02:00Z"}
```

Issue cần paymentId UUID, paidAt Instant, đủ chính xác từng dòng đã giữ và số lượng. Không gộp, thêm, thiếu hay lặp dòng. Sai khớp ghi đối soát F13, giữ R và bảo vệ bằng chứng đã thu. Không yêu cầu khách trả lại tiền lần nữa. Sửa payload dùng thao tác mới sau khi đối chiếu. Thành công trừ S và R một lần cho toàn đơn.

```json
{"tenantId":"00000000-0000-4000-8000-000000000084","orderId":"00000000-0000-4000-8000-000000000079","operationId":"00000000-0000-4000-8000-000000000066","paymentId":"00000000-0000-4000-8000-000000000077","paidAt":"2026-12-18T09:01:00Z","items":[{"orderItemId":"00000000-0000-4000-8000-000000000076","productId":"00000000-0000-4000-8000-000000000080","quantity":2}]}
```
```json
{"stockOperationId":"00000000-0000-4000-8000-000000000067","reservationId":"00000000-0000-4000-8000-000000000082","committedAt":"2026-12-18T09:01:01Z","lineTransactions":[{"orderItemId":"00000000-0000-4000-8000-000000000076","productId":"00000000-0000-4000-8000-000000000080","saleTransactionId":"00000000-0000-4000-8000-000000000083"}]}
```

R17 nhận từ Order hoặc Payment khi tiền đến sau nhả. note tùy chọn. Alert chống trùng theo tenant, loại và reservation. Chủ hộ nhận cảnh báo ngay. Không tái giữ, xuất, lấy hàng đơn khác hay tự hoàn tất đơn. Order/Payment đối soát hoặc hoàn tiền.

```json
{"tenantId":"00000000-0000-4000-8000-000000000084","orderId":"00000000-0000-4000-8000-000000000079","paymentId":"00000000-0000-4000-8000-000000000077","paidAt":"2026-12-18T09:12:00Z","note":"Thu muộn"}
```
```json
{"alertId":"00000000-0000-4000-8000-000000000068"}
```

Khóa theo tenant + operationType + operationId UUID (reserve/issue) hoặc requestKey (release). Inventory tính hash từ nội dung nghiệp vụ chuẩn hóa, kiểm tra caller. Giữ nguyên các trường và thứ tự dòng khi retry sau mất response. Thành công trả lại kết quả đã lưu. Cùng khóa đổi nội dung trả 409 IDEMPOTENCY_CONFLICT. Khi đang xử lý, tra operation và by-order trước khi retry. Không tạo thao tác xuất khác khi chưa rõ kết quả.

400 INVALID_REQUEST, INVALID_LINE, DUPLICATE_ORDER_ITEM, DUPLICATE_ORDER_PRODUCT, PAYMENT_PROOF_REQUIRED. 404 RESERVATION_NOT_FOUND. 409 gồm lỗi giá, RESERVATION_LINE_MISMATCH, PAYMENT_NOT_CLOSED, PAYMENT_UNRESOLVED, RESERVATION_PAID, RESERVATION_ALREADY_COMMITTED. Đọc lineErrors cho từng dòng, availableQuantity nếu có. Khi 503 hoặc mất kết nối, giữ trạng thái chờ và retry cùng khóa.

### Đối soát khi đến hạn

| Method | Caller → receiver | Trạng thái |
|---|---|---|
| POST /internal/orders/{orderId}/verify-and-close-unpaid | Inventory → Order | Order báo đã triển khai và test PostgreSQL. Inventory đã thử mock, chưa xác minh receiver, mặc định tắt |

Gửi X-Internal-Service-Credential riêng của inventory-service, X-Tenant-Id trùng tenantId trong body và Idempotency-Key dạng chuỗi `close-unpaid:{reservationId}`. Body và phản hồi 2xx mẫu

```json
{"tenantId":"00000000-0000-4000-8000-000000000084","orderId":"00000000-0000-4000-8000-000000000079","reservationId":"00000000-0000-4000-8000-000000000082"}
```
```json
{"outcome":"CLOSED_UNPAID"}
```

TTL 10 phút cố định. Order tuần tự hóa bắt đầu thu và đóng theo tenant/order/reservation cùng Payment. Không dùng GET rồi POST để suy ra an toàn. Sau hạn cấm bắt đầu lượt thu mới. CLOSED_UNPAID chỉ sau khi xác minh chưa thu, không còn giao dịch có thể thành công và đã khóa mọi lần thu tiếp. Một lần thất bại chưa đủ. PAID giữ R chờ issue. UNKNOWN hoặc PROCESSING giữ R. Thiếu guarantee thì để client tắt. Nếu cơ chế hiện tại không thể khóa nguyên tử, cần thỏa thuận API guarantee có trạng thái bền vững trước chuyển đổi.

Idempotency nội bộ của manual dùng tenant + RECHECK_RESERVATION + requestKey, ràng buộc actor và reservation. Retry cùng thao tác giữ nguyên requestKey. Lần kiểm tra mới dùng requestKey riêng. Scheduler, manual, crash, restart và lease takeover đều dùng cùng key HTTP theo reservation. Bộ đếm trong 005 không tham gia tạo key. Checkpoint hợp lệ được finalize theo token và fence. Không chấp nhận kết quả muộn ghi đè PAID.

R15 theo trao đổi đợt 16 kiểm tra ngay khi hết hạn, mỗi 30 giây trong 5 phút đầu rồi mỗi 5 phút. Thời gian thực tế có độ trễ polling và gọi mạng. Từ mốc 5 phút chưa rõ thì cảnh báo Chủ hộ một lần. R16 chỉ Chủ hộ đúng hộ được yêu cầu kiểm tra lại, không có quyền ép nhả.

### Credential

Bảng này chỉ áp dụng cho các luồng X-Internal-Service-Credential. Không gửi danh tính qua header tự khai. Bên nhận cấu hình map serviceId → giá trị riêng, khớp biến caller. Không trùng giữa các caller. 401 INVALID_INTERNAL_CREDENTIAL khi thiếu/sai, 403 INTERNAL_SERVICE_FORBIDDEN khi sai quyền trên Inventory. Tenant từ Order đã xác thực phải đi cùng mọi request và khớp tài nguyên. Credential dịch vụ không tự chứng minh quyền người dùng trong hộ.

| Caller → receiver | Identity | URL, biến caller | Map receiver và quyền |
|---|---|---|---|
| Order → Product | order-service | PRODUCT_SERVICE_URL, ORDER_PRODUCT_CREDENTIAL | product.internal-auth.credentials[order-service], đọc Product |
| Order → Inventory | order-service | INVENTORY_SERVICE_URL, ORDER_INVENTORY_CREDENTIAL | inventory.internal-auth.credentials[order-service], count-status, reservations và operations nêu trên |
| Inventory → Product | inventory-service | PRODUCT_SERVICE_URL, INVENTORY_INTERNAL_SERVICE_CREDENTIAL | product.internal-auth.credentials[inventory-service], đọc Product |
| Inventory → Order | inventory-service | ORDER_SERVICE_URL, INVENTORY_ORDER_SERVICE_CREDENTIAL | Cần cấu hình quyền verify-and-close-unpaid và POST /internal/orders/events |
| Payment → Inventory | payment-service | Chờ Payment cung cấp cấu hình | inventory.internal-auth.credentials[payment-service], chỉ late-payment-alert |

Có thể bind qua Spring application config hoặc SPRING_APPLICATION_JSON với đúng key có dấu gạch ngang. INVENTORY_ORDER_IDEMPOTENT_CLOSE_ENABLED mặc định false. Chỉ bật sau khi kiểm chứng guarantee và replay phía nhận. Không dùng credential gọi Product thay cho Order.

### Replay, recovery và sự kiện

Order xác nhận cùng key `close-unpaid:{reservationId}` phải hỏi lại Payment sau UNKNOWN hoặc PROCESSING. Chỉ PAID và CLOSED_UNPAID được lưu replay. Timeout, lỗi transport và response không rõ giữ nguyên R. Cần thử đồng thời, mất phản hồi và sai tenant/order/reservation với receiver thật. Chưa thấy endpoint trong source Order đã fetch (main 9a55133, codex/order-payment-pos b29e769).

Sau mất phản hồi xuất, ưu tiên retry cùng operationId, cùng dữ liệu và thứ tự dòng. GET by-order lấy created_at DESC rồi reservation_id DESC. Đối chiếu đúng reservationId trước khi dùng. Khi COMMITTED, stockOperationId và lineTransactions lấy từ SALE_OUT. Mỗi dòng có stockOperationId, orderItemId, productId và saleTransactionId. Nếu không có ledger thì trả null và danh sách trống, cần đối soát.

#### POST /internal/orders/events

Inventory ghi outbox cùng transaction chuyển VERIFIED sang EXPIRED sau CLOSED_UNPAID. Relay gửi `com.ragpos.common.outbox.EventEnvelope` theo mẫu dưới đây. occurredAt lấy từ created_at của outbox. expiredAt là thời điểm nhả thực tế. tenantId nằm ở envelope, payload gửi đi chỉ có bốn trường.

```json
{
  "eventId": "00000000-0000-4000-8000-000000000091",
  "tenantId": "00000000-0000-4000-8000-000000000084",
  "sourceService": "inventory-service",
  "eventType": "RESERVATION_EXPIRED",
  "schemaVersion": 1,
  "aggregateType": "RESERVATION",
  "aggregateId": "00000000-0000-4000-8000-000000000082",
  "occurredAt": "2026-12-18T09:10:01Z",
  "payload": {
    "reservationId": "00000000-0000-4000-8000-000000000082",
    "orderId": "00000000-0000-4000-8000-000000000079",
    "expiredAt": "2026-12-18T09:10:00Z",
    "reasonCode": "EXPIRED"
  }
}
```

Dùng X-Internal-Service-Credential của Inventory → Order, X-Tenant-Id và Idempotency-Key bằng eventId. Retry giữ nguyên eventId và occurredAt. Mặc định INVENTORY_ORDER_EXPIRY_CALLBACK_ENABLED=false, chưa cấu hình thì giữ PENDING. Relay chung không định nghĩa ACK nghiệp vụ. Inventory nhận 2xx rỗng hoặc JSON object, retry khi timeout, non-2xx hoặc body lỗi. Cần kiểm tra ACK thật khi chạy chung. HTTP có thể giao nhiều lần.

Order kiểm tra identity, tenant, version, orderId và reservationId. Chỉ chuyển CANCELLED với lý do RESERVATION_EXPIRED khi đơn đang chờ thanh toán, thu đã CLOSED_UNPAID và reservation hiện hành đã EXPIRED. Deduplicate eventId nguyên tử với cập nhật đơn. Event cũ không hủy lượt giữ mới hoặc đơn đã thu. Không suy ra thanh toán bị hủy từ timeout.

Ví dụ envelope logic, chưa phải lựa chọn wire format.

```json
{"eventId":"00000000-0000-4000-8000-000000000099","tenantId":"00000000-0000-4000-8000-000000000084","eventType":"RESERVATION_EXPIRED","schemaVersion":1,"aggregateType":"RESERVATION","aggregateId":"00000000-0000-4000-8000-000000000082","payload":{"tenantId":"00000000-0000-4000-8000-000000000084","reservationId":"00000000-0000-4000-8000-000000000082","orderId":"00000000-0000-4000-8000-000000000079","expiredAt":"2026-12-18T09:10:00Z","reasonCode":"EXPIRED"}}
```

### Bảy luồng phối hợp

#### Giữ và thu thành công

```mermaid
sequenceDiagram
    Order->>Inventory: Reserve
    Inventory->>Product: Pre-check và post-check P15
    Inventory-->>Order: ACTIVE VERIFIED
    Order->>Inventory: Guarantee QR hoặc Payment gọi cho cash
    Inventory-->>Order: Giữ hàng còn hạn
    Order->>Payment: Bắt đầu thu trong hạn
    Payment-->>Order: PAID
    Order->>Inventory: Issue
    Inventory-->>Order: COMMITTED
```

#### Đang thu lúc hết hạn

```mermaid
sequenceDiagram
    Inventory->>Order: Verify and close
    Order->>Payment: Kiểm tra nguyên tử
    Payment-->>Order: PROCESSING
    Order-->>Inventory: UNKNOWN
    Inventory->>Inventory: Giữ R và lên lịch
```

#### Chưa thu và đã khóa

```mermaid
sequenceDiagram
    Inventory->>Order: Verify and close
    Order->>Payment: Xác minh và khóa thu
    Payment-->>Order: Đã khóa
    Order-->>Inventory: CLOSED_UNPAID
    Inventory->>Inventory: EXPIRE và outbox
```

#### Chưa rõ kết quả

```mermaid
sequenceDiagram
    Inventory->>Order: Key A
    Order-->>Inventory: UNKNOWN
    Inventory->>Inventory: Ghi lịch sử và R15
    Inventory->>Order: Cùng Key A
    Order-->>Inventory: PAID
```

#### Đã thu chờ kho

```mermaid
sequenceDiagram
    Payment-->>Order: PAID
    Order->>Order: PAID_PENDING_STOCK
    Order->>Inventory: Issue K
    Inventory--xOrder: Mất phản hồi
    Order->>Inventory: Issue K
    Inventory-->>Order: Cùng stockOperationId
    Order->>Order: COMPLETED
```

#### Crash sau HTTP

```mermaid
sequenceDiagram
    Inventory->>Order: Key A
    Order->>Order: Lưu kết quả terminal A
    Order--xInventory: Crash trước checkpoint
    Inventory->>Order: Lease mới cùng A
    Order-->>Inventory: Replay A
    Inventory->>Inventory: Kiểm tra fence và finalize
```

#### Thu muộn sau nhả

```mermaid
sequenceDiagram
    Payment-->>Order: PAID muộn
    Order->>Inventory: late-payment-alert
    Inventory->>Owner: R17 đúng hộ
    Order->>Payment: Đối soát hoặc hoàn tiền
```

### Runbook chạy chung đợt 17

Chỉ dùng môi trường test cô lập có Inventory 005. Ghi SHA của cả hai phía. Cấu hình credential riêng theo bảng trên và kiểm tra quyền từng chiều trước khi bật hai cờ close và event trong môi trường test. Bật scheduler expiry và outbox. Chuẩn bị Chủ hộ, thu ngân, tenant thứ hai để thử cách ly, sản phẩm ACTIVE giá 25.000 VND, version đã đọc, tồn S=10, giữ R=0, không kiểm kê. Mỗi ca dùng đơn và dữ liệu tồn độc lập, giữ 2 đơn vị. Ghi tenantId, orderId, reservationId, orderItemId, paymentId, operationId, eventId và mốc UTC. Che credential trong log. Dùng proxy test cắt phản hồi sau commit hoặc điểm dừng có kiểm soát phía receiver.

| Ca | Thao tác | Kết quả cần đối chiếu |
|---|---|---|
| 1. Cạnh tranh | Mở thu trước hạn. Cho PAID thắng trước khi đóng, sau đó dùng đơn khác để CLOSED_UNPAID thắng trước khi Payment hoàn tất | PAID giữ R=2 đến issue, sau issue S/R=8/0 và không phát expiry. Đóng thắng thì cấm thu tiếp, S/R=10/0, một EXPIRE và một event. Chỉ đơn chờ đủ điều kiện bị hủy |
| 2. Mất phản hồi đóng | Thử UNKNOWN rồi đóng, cắt response sau commit Order. Đợi scheduler hoặc manual. Sau đó làm mất ACK event, phát lại cả khi đã thay reservation hoặc đã trả tiền | Một key close, UNKNOWN được đánh giá lại, một quyết định terminal, một eventId, tối đa một lần hủy. Không hủy đơn đã trả hoặc reservation mới |
| 3. Mất phản hồi issue | Sau PAID cắt response sau commit Inventory. Gọi lại cùng operationId và payload rồi GET by-order | COMMITTED đúng reservation, cùng stockOperationId, saleTransactionId khớp từng orderItemId, một SALE_OUT mỗi dòng, S/R=8/0 |
| 4. Đang thu | Guarantee trước hạn, để PROCESSING qua phút 10 và 15. Gửi release trễ. Kiểm tra trước và sau khi có kết quả cuối | 409, S/R=10/2, không expiry. Theo dõi nhịp 30 giây rồi 5 phút, chỉ một cảnh báo. Sau CLOSED_UNPAID thử late-payment-alert hai lần cùng paymentId, một R17, S/R=10/0 |
| 5. P15 | Đổi giá sau lookup. Lặp với giá giữ nguyên nhưng tăng version. Xác nhận lại rồi reserve bằng operationId mới | 409 PRICE_CHANGED_BEFORE_RESERVE có currentSellingPrice từng dòng, R=0. Sau xác nhận R=2. Thử thêm bỏ version với giá đúng. Chỉ mở thu khi ACTIVE + VERIFIED còn hạn và đã guarantee |

Đối chiếu theo tenant và các ID đã ghi giữa Payment, Order và stock_reservations, inventory_balances, reservation_history, reservation_reconciliations, operation_requests, stock_transactions, inventory_alerts và outbox_events. Kiểm tra PENDING → PUBLISHED và số lần xử lý thực tế bên Order. Giữ lại kết quả đã ẩn thông tin nhạy cảm. Dừng thử nếu S/R lệch, phát sinh thu trùng hoặc không xác định được giao dịch cuối.

## Nhận hàng trả từ Sales và Inventory

Sales quyết định duyệt và hoàn tiền. `canReceiveStock` trên danh sách, chi tiết và snapshot nội bộ yêu cầu đã duyệt, trạng thái APPROVED hoặc PROCESSING, tiến độ PENDING hoặc PARTIAL và ít nhất một dòng còn được nhận. Refund FAILED vẫn được nhận. Inventory từ chối tạo mới nếu flag thiếu hoặc false. Triển khai Order trước Inventory.

Hai màn dùng ReturnReceiveDrawer. Đọc `GET /api/inventory/return-receipts/source/{returnId}` để lấy số kho đã ghi nhận, gồm hỏng, theo từng dòng. `remainingAllowed` bị giới hạn cả theo dòng trả và SALE_OUT. Khi `syncPending` đúng, dùng số kho và chờ Sales cập nhật.

Gửi `POST /api/inventory/return-receipts` với Idempotency-Key, returnId và lines gồm returnItemId, expectedReceivedQuantity (số đã ghi nhận lúc mở), receivedQuantity (lần này), damagedQuantity, damageReasonCode và damageReasonDetail. OTHER cần mô tả. DTO cũ dùng sellableQuantity thay cho receivedQuantity, cùng kiểm tra hạn mức và lý do hỏng. Không trộn hai cách nhập. Retry giữ nguyên key và nội dung. Tra operation CONFIRM_RETURN_RECEIPT, giữ RETURN_IN cho khóa cũ. Không gửi lại khi chỉ lỗi tải danh sách.

Sau commit, Inventory gửi lũy kế theo dòng đến `POST /internal/returns/{returnId}/stock-received`. T14 dùng `POST /internal/orders/events`, EventEnvelope v1 RETURN_DISCREPANCY_REPORTED, caller inventory-service, X-Tenant-Id cùng tenant, Idempotency-Key bằng eventId. Payload có incidentId, returnId, orderId, receiptId, receiptItemId, productId, discrepancyType, description, reportedBy, reportedAt. Order xác minh liên kết, lưu order_history và deduplicate bằng operation_requests. ACK 204 kể cả khi phát lại thành công. Không sửa tiến độ hoặc tiền hoàn. Bật relay outbox với URL và credential Order hợp lệ.

Tra lịch sử `GET /api/inventory/return-receipts/page?q=&page=0&size=20` theo ID phiếu, yêu cầu, đơn hoặc orderNumber đã lưu trong kết quả mới. Phiếu cũ chưa lưu mã đơn vẫn tìm được bằng UUID. Xem chi tiết qua `/{receiptId}`, sự cố qua `/{receiptId}/incidents`, kết quả kiểm kê qua `/incidents/{incidentId}/link` dưới cùng prefix. Chỉ Chủ hộ và người đếm được xem kết quả liên kết. Điều chỉnh đã duyệt chỉ đổi tồn.
