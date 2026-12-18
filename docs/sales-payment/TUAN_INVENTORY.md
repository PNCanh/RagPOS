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

**Chặn tích hợp.** main 9a55133 có InternalReservationController cùng base path, GET /{id}, POST /{id}/guarantee và /commit. QrReservationGuardHttpClient gọi guarantee. Hai bản reserve/release khác DTO. Không đăng ký đồng thời hai controller. Nhóm cần chốt chuyển đổi client, trách nhiệm giữ hàng, schema và xử lý đơn đang thu trước khi hợp nhất. Chưa có bằng chứng hai bên chấp thuận thay guarantee bằng verify-and-close-unpaid.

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

1–200 dòng, duy nhất theo cả productId và orderItemId. Số lượng dương, NUMERIC(18,3), scale nguyên 0 hoặc 3 theo unitCode. Giá VND nguyên, gửi đúng sellingPrice. Order gửi version (Long). DTO cho phép null, khi đó bỏ qua so sánh version. Khi có version, đổi version dù giá giữ nguyên vẫn yêu cầu xác nhận lại. Inventory kiểm tra trước giữ và sau ghi toàn đơn. Sai trước giữ thì không tăng R. Sai lúc post-check thì bù toàn bộ R. Order hiển thị giá hiện tại, xin xác nhận lại và dùng operationId mới. Giá chốt thành công được Order lưu theo dòng, cập nhật Product sau đó không định giá lại.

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

### Endpoint đề xuất, chờ Order/Payment xác nhận

| Method | Caller → receiver | Trạng thái |
|---|---|---|
| POST /internal/orders/{orderId}/verify-and-close-unpaid | Inventory → Order | Client HTTP đã thử mock, receiver chưa xác minh, mặc định tắt |

Header Idempotency-Key là UUID. Body và phản hồi 2xx mẫu

```json
{"tenantId":"00000000-0000-4000-8000-000000000084","orderId":"00000000-0000-4000-8000-000000000079","reservationId":"00000000-0000-4000-8000-000000000082"}
```
```json
{"outcome":"CLOSED_UNPAID"}
```

TTL 10 phút cố định. Order tuần tự hóa bắt đầu thu và đóng theo tenant/order/reservation cùng Payment. Không dùng GET rồi POST để suy ra an toàn. Sau hạn cấm bắt đầu lượt thu mới. CLOSED_UNPAID chỉ sau khi xác minh chưa thu, không còn giao dịch có thể thành công và đã khóa mọi lần thu tiếp. Một lần thất bại chưa đủ. PAID giữ R chờ issue. UNKNOWN hoặc PROCESSING giữ R. Thiếu guarantee thì để client tắt. Nếu cơ chế hiện tại không thể khóa nguyên tử, cần thỏa thuận API guarantee có trạng thái bền vững trước chuyển đổi.

Khóa manual theo tenant + RECHECK_RESERVATION + requestKey, ràng buộc actor và reservation. Khóa HTTP riêng dùng UUID.nameUUIDFromBytes UTF-8 của `close-v1:{tenantId}:{reservationId}:{reconciliation_attempts}`. Lưu bộ đếm trong 005. Scheduler và manual dùng chung lượt. Timeout, crash, lỗi HTTP hoặc outcome không hợp lệ giữ nguyên bộ đếm. Retry sau takeover dùng lại key. Sau khi commit UNKNOWN/PROCESSING hợp lệ, lần đối soát mới dùng key mới. Checkpoint đúng token/fence được finalize không gọi lại. Receiver phải lưu và replay kết quả theo key và payload, chống trùng kể cả khi xử lý đồng thời, từ chối thay payload. Chưa có đảm bảo exactly-once xuyên dịch vụ.

R15 đề xuất kiểm tra ngay khi hết hạn, mỗi 30 giây trong 5 phút đầu rồi mỗi 5 phút. Chờ Payment chốt lịch. Quá 5 phút chưa rõ thì cảnh báo Chủ hộ một lần. R16 chỉ Chủ hộ đúng hộ được yêu cầu kiểm tra lại, không có quyền ép nhả.

### Credential

Mọi chiều dùng X-Internal-Service-Credential. Không gửi danh tính qua header tự khai. Bên nhận cấu hình map serviceId → giá trị riêng, khớp biến caller. Không trùng giữa các caller. 401 INVALID_INTERNAL_CREDENTIAL khi thiếu/sai, 403 INTERNAL_SERVICE_FORBIDDEN khi sai quyền trên Inventory. Tenant từ Order đã xác thực phải đi cùng mọi request và khớp tài nguyên. Credential dịch vụ không tự chứng minh quyền người dùng trong hộ.

| Caller → receiver | Identity | URL, biến caller | Map receiver và quyền |
|---|---|---|---|
| Order → Product | order-service | PRODUCT_SERVICE_URL, ORDER_PRODUCT_CREDENTIAL | product.internal-auth.credentials[order-service], đọc Product |
| Order → Inventory | order-service | INVENTORY_SERVICE_URL, ORDER_INVENTORY_CREDENTIAL | inventory.internal-auth.credentials[order-service], count-status, reservations và operations nêu trên |
| Inventory → Product | inventory-service | PRODUCT_SERVICE_URL, INVENTORY_INTERNAL_SERVICE_CREDENTIAL | product.internal-auth.credentials[inventory-service], đọc Product |
| Inventory → Order | inventory-service | INVENTORY_ORDER_BASE_URL, INVENTORY_ORDER_SERVICE_CREDENTIAL | Chờ Order xác nhận map và quyền verify-and-close-unpaid |
| Payment → Inventory | payment-service | Chờ Payment cung cấp cấu hình | inventory.internal-auth.credentials[payment-service], chỉ late-payment-alert |

Có thể bind qua Spring application config hoặc SPRING_APPLICATION_JSON với đúng key có dấu gạch ngang. INVENTORY_ORDER_IDEMPOTENT_CLOSE_ENABLED mặc định false. Chỉ bật sau khi kiểm chứng guarantee và replay phía nhận. Không dùng credential gọi Product thay cho Order.

### Bảy luồng phối hợp

#### Giữ và thu thành công

```mermaid
sequenceDiagram
    Order->>Inventory: Reserve
    Inventory->>Product: Pre-check và post-check P15
    Inventory-->>Order: ACTIVE VERIFIED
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
    Inventory->>Order: Key B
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
    Order->>Order: Lưu kết quả A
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
