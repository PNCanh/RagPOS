# Handoff 19 (T19): Review vòng service (T07–T18)

- **Trạng thái:** HOÀN THÀNH (chỉ review). Không sửa code, cấu hình hay script. Không commit.
- **Người thực hiện:** Claude Opus, nhánh `merge/conflict-pr11-pr15` @ 4d46524, so với `main` (`git diff main...HEAD`, 227 file) cùng các script chưa track `scripts/e2e*.{sh,py,ps1}`.
- **Căn cứ:** 06 (§1, §2, §6 quyết định PM), các handoff 07–18 (mục "vấn đề mở / cho T19"). Đã đọc trực tiếp mã: ragpos-common (filter, JWT, session, idempotency, client), payment (QR, webhook, cash `hasPending`, refund), order (QR checkout, callback, return, client, cash cũ), inventory (reservation, guarantee, expiry, return receipt), report (inbox, ingest, reconciliation, export), compose, gateway, initdb, auth 003, CI.
- **Kiểm chứng đã chạy:**
  1. Chương trình Java nhỏ dùng `spring-web 7.0.9` (cùng bản Spring Boot 4.1.1): `PathPattern("/internal/events")` **khớp** `/internal;x=1/events` và `/%69nternal/events`.
  2. Bản sao `services/payment-service` trong thư mục scratchpad (repo không đổi), thêm 1 test MockMvc dùng filter thật: `GET /internal/refunds/succeeded` → **401**; `GET /internal;x=1/refunds/succeeded` → **200**; `GET /%69nternal/refunds/succeeded` → **200**, không gửi secret nào.
  3. Không chạy lại toàn bộ test suite và không dựng Docker. Số liệu test lấy từ các handoff (điều phối đã chạy lại trên PG).

## 1. Kết luận

**CHƯA sẵn sàng merge vào `main`.** Có 3 blocker, đều sửa nhỏ (ước tính tổng ≤ 1 ngày):

| # | Blocker | Mức |
|---|---|---|
| B1 | Bỏ qua filter xác thực bằng biến thể đường dẫn (`;param`, percent-encoding). Hệ quả: feed refund đa tenant của payment lộ ra **không cần secret**; trong report và customer, JWT của người dùng thường vào được `/internal/**` (report: ghi sự kiện vào **bất kỳ tenant nào**) | High (đã xác nhận bằng test) |
| B2 | API công khai không trả `orderItemId`, nên client không tạo được phiếu trả hàng (T18 4.1) | High |
| B3 | Compose không truyền `BOOTSTRAP_ADMIN_PASSWORD`: stack mới không có SYSTEM_ADMIN, không duyệt được tenant nào (T18 4.3) | Medium (cấu hình, 2 dòng) |

Những phần thiết kế chắc chắn, đã kiểm trong mã:
- So sánh secret nội bộ bằng `MessageDigest.isEqual`; secret rỗng thì fail-closed.
- Kiểm session từ xa fail-closed. JWT bắt buộc `iss`, key HS256 dài ít nhất 32 byte.
- HMAC webhook tính trên raw body, so sánh hằng thời gian; chữ ký sai thì không ghi DB; dedupe bằng `ON CONFLICT`. Mock bị chặn bởi `PAYMENT_MOCK_ENABLED` (compose mặc định `false`).
- Khóa advisory chung giữa cash và QR ở payment.
- Một `OrderCompleted` cho mỗi đơn: `recordPaid` và `complete` đều khóa dòng `orders`; có test song song.
- Refund kiểm `refunded + reserved ≤ amount` dưới `FOR UPDATE`; có test 8 luồng.
- Tổng trả hàng cộng dồn được kiểm dưới khóa `order_items FOR UPDATE`.
- `IdempotencyService` dùng `ON CONFLICT DO NOTHING`, giữ được transaction.
- Scheduler mặc định tắt và được bật tường minh trong compose.

## 2. Bảng phát hiện (theo mức độ)

| ID | Mức | Vị trí | Kịch bản lỗi cụ thể | Đề xuất sửa | Chặn merge? |
|---|---|---|---|---|---|
| F1 | **High** | `ragpos-common/.../security/AuthenticationFilter.java:62-81` (`getRequestURI()` thô + `AntPathMatcher`, chọn nhánh internal bằng `path.startsWith("/internal/")`); `payment-service/.../InternalRefundController.java:43-47` (feed không có tham số `AuthenticatedPrincipal`); `report-service/.../InternalEventController.java:36-43` (lấy tenant từ `envelope.tenantId()`); `customer-service/.../InternalCustomerController.java:25` | Spring MVC so khớp handler trên path đã bỏ `;param` và đã decode, còn filter so khớp URI thô. (a) **payment**: `GET /internal;x=1/refunds/succeeded` không khớp include-path nên filter bỏ qua, và handler không cần principal nên trả 200 với refund của mọi tenant (đã xác nhận). Ai vào được mạng docker (rag-service, web, container bị chiếm) đều đọc được. (b) **report/customer** (include-paths rỗng = mọi path): `POST /%69nternal/events` không bắt đầu bằng `/internal/` nên đi nhánh JWT. Một người dùng đăng nhập bất kỳ (kể cả SALES_STAFF) tới thẳng report:8085 (cổng host bind 127.0.0.1) sẽ vào `InternalEventController` và chèn `OrderCompleted`/`RefundSucceeded` giả cho tenant tùy ý, làm sai báo cáo. Customer: đọc khách hàng mà không cần `customer.manage`/`sales.order.create`. (c) order/inventory: filter bị bỏ qua nhưng handler cần principal, nên resolver trả 401 (fail-closed). Chưa xác nhận trên Tomcat thật, đã xác nhận ở MockMvc và thư viện PathPattern | Trong filter, lấy path đã chuẩn hoá (`ServletRequestPathUtils`/`UrlPathHelper` với decode và bỏ `;`), hoặc trả 400 cho URI có `;`, `%2e`, `%2f`, ký tự encode trong phần path trước khi so khớp. Phòng thủ thêm: mọi controller `/internal/**` nhận `AuthenticatedPrincipal` và yêu cầu `principal.internal()` (helper `requireInternal()`). Thêm test `;`/`%69` cho cả 5 service | **Có** |
| F2 | **High** | `order-service/.../application/query/FindOrder.java:81` (`Item` thiếu `orderItemId`), `DraftOrderPersistence.java:95` | `POST /api/returns` bắt buộc `lines[].orderItemId`, nhưng không API công khai nào trả id này (`GET /api/orders/{id}`, `/receipt`, `/api/returns` đều không có). UI/khách không tạo được phiếu trả; E2E phải đọc DB | Thêm `orderItemId` vào `FindOrder.Item` (JSON chỉ thêm trường, tương thích ngược) và vào query `findItems`. Phải bỏ ràng buộc "không sửa FindOrder" của 06 §3 (cần PM gật đầu). Phương án khác: `POST /api/returns` nhận `productId` (UNIQUE theo đơn) | **Có** |
| F3 | **High** | `inventory-service/.../JdbcReservationStore.java:276-290` (bỏ qua hold đã guarantee), `order-service/.../QrCheckout.java:233` (guarantee mỗi lần mở QR) | Thu ngân mở QR rồi khách bỏ đi, hoặc QR FAILED/EXPIRED/hủy. Hold đã guaranteed **không bao giờ** hết hạn, nên hàng bị giữ vô hạn và **chặn mở kiểm kê** sản phẩm đó (`PRODUCT_HAS_ACTIVE_RESERVATION`). Chỉ hủy đơn bằng tay mới giải phóng. Trong POS đơn bỏ dở rất thường gặp | Cho guarantee có hạn: lưu `guaranteed_until` = `expires_at` của QR cộng một khoảng đệm trong `result_data`, scheduler chỉ bỏ qua khi `now < guaranteed_until`, sau đó vẫn hỏi `payment-state`. Hoặc order gọi `unguarantee`/`release` khi QR FAILED/EXPIRED/cancel. Cash giữ guarantee vĩnh viễn như cũ | Không (có cách hủy tay); sửa ở T23 |
| F4 | **Medium** | `order-service/.../PaymentHttpClient.java:84-93` (chỉ map `CASH_REFUSED`/`OPERATION_MISMATCH`/`ALREADY_PAID`), `CashCheckoutPersistence.java:108` (op `CASH_CHECKOUT` ghi PROCESSING trước khi gọi payment), `QrCheckoutPersistence.java:71-79` | Gọi cash khi QR đang PENDING thì payment trả 409 `PAYMENT_PENDING`, order đổi thành 503 (T18 4.2), và **op `CASH_CHECKOUT` còn PROCESSING**. Sau đó: (a) mở QR mới bị 409 `CASH_CHECKOUT_PENDING` vĩnh viễn; (b) `payment-state` = PENDING nên hold không bao giờ hết hạn; (c) cash chỉ nhận lại đúng key cũ. Nếu khách quay sang trả QR mới thì không có lối thoát, ngoài cách retry cash cùng key hoặc hủy đơn | Map `PAYMENT_PENDING` thành từ chối dứt khoát: op `FAILED` (giải phóng slot như nhánh refused) và trả 409 `PAYMENT_PENDING` cho client. Hoặc order cash kiểm attempt QR PROCESSING trước khi ghi op. Phải sửa file cũ (`PaymentHttpClient`/`CashCheckoutPersistence`), cần PM đồng ý | Không, nhưng nên sửa cùng đợt (T22) |
| F5 | **Medium** | `inventory-service/.../JdbcReturnReceiptStore.java:160` (`remaining = approved − max(order.received, local)`), `:298` (gọi `stock-received` trong transaction) | Order xử lý `stock-received` chậm (quá timeout đọc 5 giây) nhưng **commit**; inventory nhận timeout và rollback phiếu, RETURN_IN và `on_hand`. Order ghi hàng đã về (phiếu trả có thể COMPLETED), inventory không có phiếu. Gửi lại thì bị 409 `RECEIVED_EXCEEDS_APPROVED` vì `max(...)` lấy số của order. Hàng trả **mất khỏi tồn kho** mà không có cảnh báo. Ngoài ra khóa balance của sản phẩm bị giữ trong lúc gọi HTTP (tối đa 7 giây), nên mọi reserve/commit/phiếu kho của sản phẩm đó bị tuần tự hoá theo | Inventory chỉ tính phần còn lại từ phiếu CONFIRMED cục bộ (đã tuần tự hoá bằng advisory lock theo return). Order `stock-received` vốn idempotent theo `max`, nên gửi lại số cộng dồn cục bộ là an toàn. Hoặc order lưu `stockOperationId` đã nhận để phân biệt lần gọi lại. Không có deadlock phân tán (order không giữ khóa `orders` khi gọi inventory), đã rà | Không; T24 |
| F6 | **Medium** | `order-service/.../ManageReturns.java:62-71`, `ReturnPersistence.java:371-374` (scheduler chỉ lấy PENDING) | Refund FAILED (ví dụ 409 do payment chưa thu hoặc lệch tiền tệ) không được retry tự động. Không có đường hủy phiếu đã duyệt, nên phiếu treo APPROVED và đơn treo `RETURN_PROCESSING` (không tạo trả hàng mới khi `RETURNED`; vẫn được khi đơn đang RETURN_PROCESSING) | PM quyết: (a) thêm `POST /api/returns/{id}/cancel` khi refund FAILED và chưa nhận hàng; hoặc (b) scheduler retry FAILED với mã tạm thời theo backoff. Ghi rõ quy trình xử lý tay | Không; T26 |
| F7 | **Medium** | `QrCheckoutPersistence.recordPaid` (NEEDS_RECONCILIATION), `JdbcQrPaymentStore.java:210-237` (thành công muộn → EXPIRED/REJECTED) | Khách đã chuyển tiền nhưng QR hết hạn hoặc đơn đã đóng. Theo PM là REJECTED và xử lý tay, nhưng chỉ có log WARN: không có endpoint liệt kê, không có metric, không có quy trình hoàn tiền cho payment không gắn đơn. Tiền khách bị treo mà không ai biết | Thêm truy vấn/endpoint admin liệt kê `payment_notifications.processing_status='REJECTED' AND error_message IN (QR_EXPIRED, ORDER_CLOSED, ALREADY_PAID)`, op `NEEDS_RECONCILIATION` và hold `requires_reconciliation`. Viết runbook | Không; T27 |
| F8 | **Medium** | `compose.yaml`, `compose.local.yaml` (auth), `.env.example` | Xem B3. Đã grep: không có `BOOTSTRAP_ADMIN_PASSWORD`; auth đọc `${BOOTSTRAP_ADMIN_PASSWORD:}` | Thêm `BOOTSTRAP_ADMIN_PASSWORD: ${BOOTSTRAP_ADMIN_PASSWORD:-}` (và EMAIL) vào hai file compose cùng `.env.example` | **Có** |
| F9 | Medium (chưa xác nhận tác động UI) | `infra/postgres/migrations/auth_db/003_customer_product_permissions.sql` | `product.read` chỉ cấp cho OWNER và MANAGER. `ProductController` bắt buộc `product.read`, nên SALES_STAFF/WAREHOUSE_STAFF không tra cứu được danh mục sản phẩm. `sales.return.approve` vẫn chỉ OWNER có (17 §2) | PM quyết danh sách role. Nếu cần thì thêm migration 004 (cấp `product.read` cho SALES_STAFF, WAREHOUSE_STAFF; `sales.return.approve` cho MANAGER) | Không |
| F10 | Low | `report-service/.../InboxService.java:45`, `SnapshotExportService.java:120` | Hai request đồng thời cùng khóa: một bên gặp `DuplicateKeyException`, PG hủy transaction, `find` sau đó lỗi nên trả 500. Inbox: relay/reconcile gửi lại thì nhận DUPLICATE (tự lành). Export: người dùng bấm lại | Đổi sang `INSERT ... ON CONFLICT DO NOTHING RETURNING` rồi `SELECT` | Không |
| F11 | Low | `order-service/.../RefundHttpClient.java:64-79` | Body 4xx tối giản (`{"errorCode":..}`, ví dụ từ proxy) không parse được thành `ApiErrorResponse` (Jackson 3 có thể lỗi khi thiếu field primitive; chưa xác nhận) nên bị coi là UNAVAILABLE và retry mãi. Payment thật trả đúng dạng | Parse bằng record riêng `{errorCode}` và `@JsonIgnoreProperties(ignoreUnknown=true)` như `QrPaymentHttpClient` | Không |
| F12 | Low | `QrCheckout.java:214` (`catch (Unavailable \| Conflict)`) | `issue` trả Conflict (hold RELEASED/EXPIRED, chỉ xảy ra khi có người giải phóng tay) thì đơn kẹt PAID_PENDING_STOCK; scheduler retry mỗi 30 giây vô hạn, chỉ log WARN | Conflict thì đặt cờ cần đối soát (history + op) và ngừng retry | Không |
| F13 | Low | `QrCheckoutPersistence.unsettled` (chỉ quét attempt có `payment_id`) | Payment tạo QR nhưng order timeout, nên attempt PROCESSING không có paymentId. Không có TTL, `cancel` trả 409 `QR_PAYMENT_IN_PROGRESS` cho tới khi client gọi lại create. Callback thành công vẫn link được (có xử lý) | Scheduler quét thêm attempt chưa link quá N phút, gọi lại payment create với cùng IK (op id) | Không |
| F14 | Low | `payment-service/.../QrPaymentController.java:61` (`@RequestBody String rawBody`) | Provider gửi `text/plain` không ghi charset và có ký tự ngoài ASCII: chuỗi bị decode ISO-8859-1 rồi encode lại UTF-8, nên HMAC lệch và webhook hợp lệ bị từ chối (fail-closed, không phải lỗ hổng) | Nhận `byte[]` rồi tính HMAC trên byte gốc | Không |
| F15 | Low | `ReconciliationService` (cursor = `max(completed_at/refunded_at)`) | Bản ghi commit muộn nhưng timestamp sớm hơn cursor bị đối soát bỏ qua vĩnh viễn. Chỉ ảnh hưởng khi outbox cũng mất, mà outbox bền vững | Lùi cursor một khoảng an toàn (ví dụ 10 phút); ingest đã idempotent | Không |
| F16 | Low | `AuthenticatedPrincipal.hasPermission` (internal luôn true), shared secret | Ai giữ `INTERNAL_AUTH_SECRET` cũng gọi được mọi `/internal/**` của mọi tenant (ví dụ đánh dấu đơn đã trả tiền qua `payment-result`). Đây là chấp nhận rủi ro theo PM §6.1 | Ghi nhận. Bảo vệ secret, không route `/internal/**` qua gateway (đã kiểm: gateway chỉ route `/api/**` và `/api-docs/*`) | Không (đã chấp nhận) |
| F17 | Low | customer (08) | Kiểm trùng SĐT ở tầng ứng dụng nên hai request đồng thời có thể tạo trùng | Unique index một phần `(tenant_id, phone) WHERE phone IS NOT NULL` (migration) | Không |
| F18 | Low | ragpos-common `RemoteSessionVerifier` | Mỗi request vào path mới gọi auth một lần (timeout 2 giây). Auth chậm thì mọi API mới chậm hoặc 401 | Cache TTL ngắn (5–15 giây) theo `sid` + version | Không |

Ghi chú F1 (gateway): gateway WebMVC chỉ route `/api/**`. Chưa xác nhận được có biến thể `..;` nào đi qua gateway rồi khớp `/internal/**` ở service đích. Theo phân tích, `PathPattern` không chuẩn hoá `..`, nên khả năng thấp. Sửa F1 ở filter sẽ đóng luôn hướng này.

## 3. Phân loại theo trọng tâm

- **Auth:**
  - Shared secret so sánh hằng thời gian và fail-closed khi rỗng (`AuthenticationFilter.java:95-99`).
  - `/api/**` mới đều có `@RequirePermission` và lấy tenant từ JWT.
  - Session từ xa fail-closed; JWT kiểm issuer và độ dài key.
  - Lỗ hổng duy nhất là **F1**.
  - Gateway không expose `/internal/**`.
- **HMAC:** đúng thiết kế. Raw body, hằng thời gian, không ghi DB khi sai chữ ký, dedupe theo `(provider, eventId)`. Replay event cũ bị chặn bởi dedupe; event không thể dùng cho giao dịch khác vì `transactionId` nằm trong body đã ký. Không có timestamp/nonce, nhưng chấp nhận được với mock. Chỉ có F14.
- **Race/locking:**
  - Cash/QR: payment dùng advisory lock, order dùng khóa dòng, hai bên chặn chéo qua kiểm trạng thái. Payment là chốt chặn cuối (cùng unique `payments_one_paid_per_order_uq`). Lỗ còn lại là F4 (về UX/trạng thái, không gây thu tiền hai lần).
  - Một `OrderCompleted`: đúng.
  - Refund `≤ amount`: đúng.
  - Trả hàng cộng dồn: đúng.
  - Guarantee vs expire: đúng. Đã rà thứ tự khóa (idempotency row → reservation `FOR UPDATE`; `isGuaranteed` đọc trạng thái đã commit sau khi có khóa).
  - stock-received vs refund-result: cả hai khóa `orders` rồi `return_requests`, `settle` cho kết quả như nhau dù đến theo thứ tự nào (có test).
  - Inventory gọi order khi đang giữ khóa: không deadlock, nhưng có F5.
  - Report DuplicateKey: F10.
- **Idempotency:**
  - Mọi POST mới đều bắt buộc `Idempotency-Key`: QR, reserve, receipt, return, refund, QR payment, export.
  - Cùng key với body khác trả 409 `IDEMPOTENCY_KEY_REUSED` (common). QR ở order dùng hash của key cho từng đơn.
  - Commit và guarantee idempotent theo `reservationId`.
  - Outbox/inbox dedupe theo `(tenant, source, event_id)`. Report còn dedupe theo `order_id`/`refund_id` (PK `report_orders`), nên outbox và reconciliation (eventId khác nhau) không đếm trùng.
- **Fail-closed/phục hồi:**
  - Scheduler mặc định tắt và bật trong compose (`ORDER_QR_RETRY_ENABLED`, `ORDER_RETURNS_REFUND_RETRY_ENABLED`).
  - Mất callback được bù bằng poll (`unsettled`) và `GET payment-status`.
  - Lỗi còn mở: F3, F6, F7, F12, F13.

## 4. Phán quyết cho từng vấn đề mở trong handoff 07–18

Ký hiệu: **Sửa ngay** (trước merge) / **Hoãn** (task T2x sau merge) / **Chấp nhận** (đóng, không làm).

### 07 ragpos-common
| # | Vấn đề | Phán quyết |
|---|---|---|
| 1 | Internal sai trả 401, không phân quyền theo service | Chấp nhận (PM §6.1) |
| 2 | Không cache verify-session | Hoãn (F18, T29) |
| 3 | Quyền lấy từ JWT, chỉ thu hồi khi bump auth version | Chấp nhận. Chưa xác nhận auth có tăng `user_auth_version` khi đổi quyền; ghi vào T29 để kiểm |
| 4 | Ghi đè `public-paths` thay cả danh sách mặc định | Chấp nhận (các yaml đã liệt kê đủ) |
| 5 | `DomainExceptionHandler` ưu tiên cao | Chấp nhận |
| 6 | So khớp bằng `getRequestURI()` | **Sửa ngay**: đây là gốc của F1 |
| 7 | `target/` | Chấp nhận |

### 08 customer
| # | Vấn đề | Phán quyết |
|---|---|---|
| 1 | Session thật qua compose | Đóng (E2E T18 đã chạy với `remote`) |
| 2 | Trùng SĐT khi đồng thời | Hoãn (F17) |
| 3 | Sandbox/target | Chấp nhận |

### 09 inventory reservations
| # | Vấn đề | Phán quyết |
|---|---|---|
| 1 | Test PG chưa chạy | Đóng (điều phối chạy 86/86, rồi 100/100) |
| 2 | `payment-state` phải trả NONE khi QR chết | Đóng ở T11, nhưng bị guarantee vô hiệu hoá: xem F3 (Hoãn, T23) |
| 3 | Hold `requires_reconciliation` vẫn giữ hàng | Hoãn (gom vào F7/T27) |
| 4 | Khe hở giữa scheduler hỏi order và expire | Đóng bằng guarantee (T12). Phải giữ tính chất này khi sửa F3 |
| 5 | Replay reserve trả hold đã hết hạn | Chấp nhận (không có `/reopen`, PM §6.5) |
| 6 | Commit bỏ qua IK, idempotent theo reservation | Chấp nhận (an toàn hơn) |
| 7 | Dạng lỗi khác nhau giữa endpoint cũ và mới | Chấp nhận |
| 8 | `CountSessionExpiryScheduler` log lỗi trên H2; test d510 cần DB sạch | Chấp nhận (có sẵn từ trước; CI dùng DB mới) |

### 10 inventory return receipts
| # | Vấn đề | Phán quyết |
|---|---|---|
| 1 | Phụ thuộc T15 | Đóng |
| 2 | Hằng `RECEIVABLE` | Đóng (T15 dùng APPROVED/PROCESSING) |
| 3 | Không có luồng nháp hai bước | Chấp nhận |
| 4 | Replay trả 201 | Chấp nhận |
| 5 | Gọi HTTP trong transaction đang giữ khóa | Hoãn, nâng thành F5 vì có kịch bản mất tồn (T24) |
| 6 | d510 cần DB sạch | Chấp nhận |

### 11 order clients, customer, feed
| # | Vấn đề | Phán quyết |
|---|---|---|
| 1 | Hai cơ chế auth trong order | Chấp nhận |
| 2 | Outbox cần hai biến | Chấp nhận (compose đặt đủ) |
| 3 | Client không retry | Chấp nhận |
| 4 | Cash PROCESSING tính là PENDING | Chấp nhận, nhưng xem F4: op cash kẹt PROCESSING làm hold không bao giờ hết hạn |
| 5 | Customer INACTIVE trả 409 | Chấp nhận |
| 6 | `customerId` không có trong `GET /api/orders/{id}` | Hoãn; sửa cùng F2 nếu PM cho sửa `FindOrder` |
| 7 | Validate paging ở controller | Chấp nhận |

### 12 order QR
| # | Vấn đề | Phán quyết |
|---|---|---|
| 1 | Guarantee vĩnh viễn | Hoãn, ưu tiên cao (F3, T23) |
| 2 | `recordPaid` không kiểm trạng thái op | Chấp nhận. Order chỉ tự `markFailed` khi payment từ chối dứt khoát (nên không có payment) hoặc khi payment báo FAILED/EXPIRED, và payment không bao giờ chuyển EXPIRED sang SUCCEEDED (`JdbcQrPaymentStore.java:210`). Nếu muốn chặt hơn: chỉ nhận SUCCEEDED khi op ∈ {PROCESSING, SUCCEEDED}, còn lại NEEDS_RECONCILIATION (thay đổi 1 điều kiện) |
| 3 | Retry vô hạn khi Conflict | Hoãn (F12) |
| 4 | Scheduler mặc định tắt | Chấp nhận (compose bật) |
| 5 | `UNSUPPORTED_STATUS` với REFUND_* | Chấp nhận. Chỉ gọi `apply` khi attempt PROCESSING hoặc đơn PAID_PENDING_STOCK, mà payment chỉ sang REFUND_* sau khi đơn đã COMPLETED |
| 6 | Hủy đơn khi QR PENDING phải cancel QR trước | Chấp nhận (ghi vào tài liệu client). Có thể cải tiến sau: `cancel` tự gọi expire |
| 7 | Chỉ người tạo đơn được cancel QR | Chấp nhận, chờ PM xác nhận |
| 8 | Hai loại khóa khác nhau | Chấp nhận (§3). Phần còn lại là F4 |
| 9 | Attempt chưa có paymentId không có TTL | Hoãn (F13) |
| 10 | Không có công cụ cho NEEDS_RECONCILIATION | Hoãn (F7, T27) |
| 11 | Hai cơ chế auth | Chấp nhận |
| 12 | Khác biệt phong cách | Chấp nhận |

### 13 payment QR
| # | Vấn đề | Phán quyết |
|---|---|---|
| 1 | Test PG | Đóng (33/33, rồi 45/45) |
| 2 | Không cache session | Hoãn (F18) |
| 3 | `read.own` xem mọi payment trong tenant | Chấp nhận (chỉ lộ dữ liệu trong cùng tenant). Ghi lại |
| 4 | Actor rỗng | Chấp nhận |
| 5 | QR quá hạn khi tạo mới không báo order | Chấp nhận |
| 6 | OpenApiConfig lỗi thời | Đóng (đã sửa) |
| 7 | Khác số tiền trả 409 | Chấp nhận |
| 8 | `paid_at` theo giờ server | Chấp nhận |

### 14 payment refunds
| # | Vấn đề | Phán quyết |
|---|---|---|
| 1 | Refund luôn SUCCEEDED đồng bộ | Chấp nhận (mock/cash). Hoãn tới khi có provider thật |
| 2 | Bắt buộc actor | Đóng (T15 gửi người duyệt) |
| 3 | Mỗi return một refund | Chấp nhận |
| 4 | Feed offset paging | Chấp nhận. Phân trang theo `refunded_at` tăng dần nên bản ghi mới nối vào cuối. Rủi ro cursor nằm ở F15 |
| 5 | Feed đa tenant chỉ bảo vệ bằng secret | Chấp nhận theo PM, **nhưng** hiện không có cả secret: F1 (Sửa ngay) |

### 15 order returns
| # | Vấn đề | Phán quyết |
|---|---|---|
| 1 | Gọi payment ngoài transaction | Chấp nhận (tự lành nhờ IK `return:{id}` và scheduler bật) |
| 2 | Refund PENDING có refundId chờ callback | Chấp nhận tới khi có provider bất đồng bộ |
| 3 | `RefundHttpClient` parse 4xx | Hoãn (F11) |
| 4 | FAILED không tự retry, không có lối thoát | Hoãn, cần PM quyết (F6, T26) |
| 5 | `refundAmount` lúc tạo là ước tính | Chấp nhận |
| 6 | Mỗi return một refund | Chấp nhận |
| 7 | Hoàn tiền đơn QR chưa E2E | Hoãn (T28, thêm vào E2E) |
| 8 | Lock chain stock-received | Hoãn (F5) |
| 9 | Hai cơ chế auth | Chấp nhận |

### 16 report
| # | Vấn đề | Phán quyết |
|---|---|---|
| 1 | E2E relay, feed thật, session từ xa | Một phần đã đóng: T18 kiểm relay và session. Feed thật và `WAITING_REFERENCE` chuyển sang T28 |
| 2 | DuplicateKey trong cùng transaction | Hoãn (F10) |
| 3 | Đối soát chỉ chạy cho tenant đã biết | Chấp nhận |

### 17 infra
| # | Vấn đề | Phán quyết |
|---|---|---|
| 1 | `SPRING_APPLICATION_JSON` khó đọc | Chấp nhận (E2E đã chạy container thật nên đã kiểm gián tiếp) |
| 2 | Bỏ layer go-offline | Chấp nhận |
| 3 | Payment luôn chạy; cần `PAYMENT_INTERNAL_TOKEN` | Chấp nhận. Ghi vào ghi chú phát hành cho môi trường cloud |
| 4 | initdb chỉ chạy với volume rỗng | Chấp nhận, có ghi tài liệu chạy tay `10-ragpos.sh` (idempotent, đã kiểm chạy lại) |
| 5 | URI mặc định của gateway là localhost | Chấp nhận |

### 18 E2E
| # | Vấn đề | Phán quyết |
|---|---|---|
| 1 | Thiếu `orderItemId` | **Sửa ngay** (F2) |
| 2 | Cash khi QR PENDING trả 503 | Hoãn, ưu tiên (F4, T22). Mức nghiêm trọng hơn T18 mô tả vì op cash kẹt PROCESSING |
| 3 | Thiếu `BOOTSTRAP_ADMIN_PASSWORD` | **Sửa ngay** (F8) |
| 4 | Đưa E2E vào CI | Hoãn (T28) |

## 5. Danh sách task sửa (T20+)

| Task | Nội dung | Phạm vi file | Ước lượng | Người làm đề xuất | Trước merge? |
|---|---|---|---|---|---|
| T20 | F1: filter so khớp trên path đã chuẩn hoá (hoặc từ chối `;`/ký tự encode trong path); helper `requireInternal()` dùng ở mọi controller `/internal/**`; thêm principal cho feed refund; test `;x=1` và `%69` cho payment, report, customer, order, inventory | ragpos-common, 5 service (controller nội bộ) | S–M (0,5 ngày) | Claude opus | **Có** |
| T21 | F2: thêm `orderItemId` (và có thể `customerId`) vào `FindOrder.Item`/response; cập nhật `scripts/e2e_flow.py` bước 5.2 bỏ đường vòng DB | order-service, scripts | S (1–2 giờ) | Claude sonnet | **Có** (cần PM bỏ ràng buộc "không sửa FindOrder") |
| T22a | F8: `BOOTSTRAP_ADMIN_PASSWORD`/`EMAIL` vào compose và `.env.example`; bỏ override tạm trong e2e | compose*, .env.example, scripts/e2e.sh | XS (15 phút) | Codex low | **Có** |
| T22 | F4: map `PAYMENT_PENDING` thành 409 dứt khoát và không để op `CASH_CHECKOUT` kẹt PROCESSING; ghi rõ quy tắc giữ IK | order `PaymentHttpClient`, `CashCheckoutPersistence` | S (0,5 ngày) | Claude sonnet | Nên (cần PM cho sửa file cũ) |
| T23 | F3: guarantee có hạn cho QR (`guaranteed_until`), hoặc bỏ guarantee khi QR FAILED/EXPIRED/cancel; giữ đóng khe hở 09 §7.4; test PG | inventory reservation, order QrCheckout | M (1 ngày) | Claude opus | Không (ngay sau merge) |
| T24 | F5: inventory tính phần còn lại theo phiếu cục bộ; test kịch bản order commit nhưng inventory rollback | inventory return receipt | S (0,5 ngày) | Claude sonnet | Không |
| T25 | F10, F11, F14: `ON CONFLICT` cho inbox/export; parse lỗi refund dễ dãi; webhook nhận `byte[]` | report, order client, payment | S (0,5 ngày) | Codex medium | Không |
| T26 | F6: quyết định PM về refund FAILED (cancel phiếu hoặc auto-retry) rồi cài đặt | order returns | S–M | Claude sonnet (sau PM) | Không |
| T27 | F7, F12, F13, 09 §7.3: endpoint/truy vấn admin "cần đối soát" (late QR, NEEDS_RECONCILIATION, hold `requires_reconciliation`, PAID_PENDING_STOCK lâu); cap retry Conflict; quét attempt QR chưa link | order, payment, inventory | M (1 ngày) | Claude opus | Không |
| T28 | Mở rộng E2E: webhook HMAC hợp lệ và dedupe, hết hạn hold/QR (interval ngắn), refund đơn QR, MANAGER duyệt, hai tenant, đối soát feed thật và `WAITING_REFERENCE`, test hồi quy F1 qua cổng service; cân nhắc job CI có Docker | scripts, CI | M (1 ngày) | Claude sonnet | Không |
| T29 | F9, F17, F18, 07 §7.3: PM chốt role cho `product.read`/`sales.return.approve` (migration auth 004); unique index SĐT; cache verify-session; kiểm auth bump version khi đổi quyền | infra migrations, customer, ragpos-common | S–M | Codex medium + PM | Không |

Thứ tự đề xuất: T20, T21, T22a (blocker, chạy song song vì file không chồng nhau), chạy lại toàn bộ test và E2E, merge. Sau đó T22, T23, T24, rồi các task còn lại.

## 6. Những gì chưa xác nhận

- F1 trên Tomcat thật: đã xác nhận ở MockMvc (filter thật cùng DispatcherServlet) và ở thư viện PathPattern. Tomcat mặc định chấp nhận `;param` và `%69`, nhưng chưa chạy với container.
- F1 qua gateway (biến thể `..;`): chưa xác nhận, khả năng thấp.
- F11: chưa kiểm Jackson 3 có lỗi khi thiếu field primitive của `ApiErrorResponse` hay không (dựa theo quan sát của 15 §7.3).
- F9: chưa kiểm UI POS có cần `GET /api/products` với SALES_STAFF hay không.
- 07 §7.3: chưa kiểm auth có tăng `user_auth_version` khi đổi quyền người dùng hay không.
- Không chạy lại test suite đầy đủ của từng service; dựa trên kết quả điều phối ghi trong 09–17 và E2E của 18.
