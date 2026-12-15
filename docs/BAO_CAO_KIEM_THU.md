# Báo cáo kiểm thử bản tích hợp RagPOS

Ngày: 13/11/2026. Đầu vào đúng: `RagPOS.zip` (có Next.js, Spring Boot và cấu hình Neon/Neo4j), cùng Word 5.1–5.2. File Word mới trùng nội dung với bản đã dùng thiết kế schema. Báo cáo này thay cho kết luận dành riêng cho bộ Starter trước đây.

## Các xung đột đã xử lý

1. Compose cũ gán nhiều backend vào cùng `neondb` và tài khoản. Bản tích hợp cấu hình database/role riêng: Auth, Inventory, Sales qua Order, Reporting và Knowledge qua RAG; schema Product/Customer/Payment được chuẩn bị nhưng chưa có backend riêng.
2. Inventory Flyway V1 tạo `inventory_item` và `app_user`, khác mô hình Word. Flyway legacy được tắt mặc định; V1 giữ nguyên từng byte để không phá checksum cũ. `infra/postgres` là nguồn tạo schema Word duy nhất.
3. Report/RAG trước đây có driver nhưng chưa có JDBC datasource thực sự. Đã thêm JDBC starter và nối đúng database.
4. Readiness trước đây chỉ phản ánh trạng thái ứng dụng. Nay backend SQL kiểm tra database; RAG kiểm tra cả Neo4j. Sửa thuộc tính database Neo4j sang `spring.data.neo4j.database`.
5. Healthcheck Compose dùng `wget` nhưng image Java trước đây không bảo đảm có lệnh này. Runtime chuyển sang Temurin Java21 Alpine; đã kiểm tra `wget` thực tế.
6. Bộ local độc lập dùng file `.env.local-db`, Compose project/volume riêng, không sửa `.env` cloud hoặc tự nạp SQL vào Neon hiện có.

## Kiểm tra đã chạy và đạt

| Kiểm tra | Kết quả |
| --- | --- |
| PostgreSQL16.16 trong Docker, volume mới | PASS: khởi tạo cả8 database và đặt8 mật khẩu role từ biến môi trường |
| `infra/postgres/checks/verify.psql` | PASS: đủ51 bảng public; đối chiếu toàn bộ cột/kiểu/độ dài/precision/scale/NN bắt buộc từ Word |
| Quyền role | PASS: mỗi role CONNECT database của mình, không CONNECT7 database nghiệp vụ còn lại; không SUPERUSER/CREATEDB/CREATEROLE/REPLICATION |
| Toàn bộ `checks/smoke.psql` | PASS: Auth/Product/Customer/Inventory/Sales/Payment/Reporting/Knowledge; dữ liệu thử rollback |
| Chạy lại bootstrap trong dự án mới | PASS: không tạo bảng trùng, giữ các kết nối ứng dụng |
| TCP đăng nhập role Auth | PASS: xác thực bằng password riêng, đúng `auth_db`, đọc11 bảng |
| `pg_stat_activity` khi ứng dụng chạy | PASS:5 backend dùng đúng5 role/database, không dùng chung tài khoản postgres |
| `mvn verify` cho cả6 Spring service | PASS:6 context test, không failure/error; tạo6 JAR Java21 (classfile65); test H2 không nằm trong runtime JAR |
| Chạy6 JAR thực tế trên Java21 | PASS:6 readiness HTTP200 `{status:UP}`; Auth readiness không bị401; RAG kết nối PostgreSQL và Neo4j |
| Gateway `/api/inventory/status` | PASS: HTTP200, trả JSON của Inventory |
| Dừng PostgreSQL rồi phục hồi | PASS: Inventory readiness chuyển HTTP503/DOWN, sau khởi động database lại chuyển200/UP |
| Neo4j Community5.26.0 thực tế | PASS: khởi động, xác thực, áp dụng `infra/neo4j/init.cypher` có sẵn; RAG readiness UP |
| Frontend Next16.3.5/React19.2.8 | PASS: `npm ci`, `npm run build` (23 route), `npm run lint` trong bản kiểm thử cô lập; Node24.22.1 |
| Compose local và cloud | PASS: `docker compose config` kiểm tra cú pháp và nội suy biến đúng |
| Sao lưu/khôi phục Inventory | PASS: `pg_dump -Fc`, khôi phục vào database tạm, đủ11 bảng public; đã xóa database thử |
| Git ignore và script shell | PASS: bỏ qua env, dump, target, node_modules/.next; `bash -n` cho script |

Môi trường kiểm thử host có Java21 nhưng thiếu `ct.sym` của JDK đầy đủ. Lệnh Maven thử sử dụng cờ nguồn/đích21 thay cho `--release`; POM được bàn giao vẫn dùng Java21 chuẩn. Đây là điều chỉnh riêng của môi trường thử, không phải thay đổi code dự án.

## Giới hạn chưa kiểm chứng

Đã thử build Dockerfile Authentication, Inventory và Web. Môi trường này có filesystem7.9GB và Docker VFS; giải nén image JDK/Node báo `no space left on device` trước giai đoạn biên dịch. Vì vậy **chưa hoàn tất build và khởi động toàn bộ7 image ứng dụng bằng Compose trong phiên này**. Không có kết luận rằng luồng Docker đầy đủ đã được chạy thành công.

Để kiểm tra kết nối ứng dụng trong hạn mức, PostgreSQL chạy Docker, Neo4j chạy bản phân phối chính thức trên host, và6 JAR đã build chạy trên host với cùng cấu hình datasource. Docker runtime Java21 Alpine và `wget` được kiểm tra riêng. Frontend được build/lint trên host; chưa kiểm thử trình duyệt với toàn bộ stack Docker. Script PowerShell chưa chạy trực tiếp trên Windows. Workflow GitHub mới chưa chạy trong tài khoản của bạn.

Chưa truy cập hoặc thay đổi Neon/Neo4j cloud của bạn. Cấu hình cloud cần database/role mới, quyền quản trị phù hợp và thông tin đăng nhập riêng; không tự chuyển dữ liệu trong `neondb` cũ.

## Giới hạn nghiệp vụ trong mã nguồn đầu vào

Frontend hiện dùng dữ liệu demo trong bộ nhớ; login chưa nối Auth, thao tác bán hàng/tồn kho/báo cáo chưa có API persistence. CSDL đã được tích hợp vào hạ tầng backend nhưng không tự làm dữ liệu giao diện lưu xuốngSQL. Tổng xuyên dòng, khóa đồng thời, thanh toán, worker outbox/inbox, đối chiếu báo cáo và KnowledgeGraph pháp luật thật vẫn cần triển khai trong service.

## Chạy lại trên máy của bạn

Từ root RagPOS, sau khi mở Docker Desktop:

```powershell
.\scripts\start-local.ps1
```

Hoặc chạy kiểm tra SQL khi PostgreSQL local đã hoạt động:

```powershell
docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/verify.psql
docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/smoke.psql
```

Bộ `.github/workflows/verify.yml` sẽ kiểm tra SQL, build/test6 backend và build/lint frontend khi push/PR. Kết quả CI tương lai cần được xem ở tab Actions.

## Demo API bán hàng ngày 14/12/2026

Ca `demonstratesCashSaleThroughHttpApiWithSafeStockRetry` chạy các yêu cầu qua bộ điều phối HTTP của Spring MVC và lưu dữ liệu bằng PostgreSQL. Hồ sơ Auth, danh mục sản phẩm, Inventory và Payment dùng dữ liệu giả lập trong bộ kiểm thử.

### Cách chạy lại từ thư mục gốc RagPOS

Chuẩn bị một database PostgreSQL dành riêng cho kiểm thử. Tài khoản cần quyền tạo schema trong database đó. Bộ kiểm thử tự tạo schema riêng, nạp DDL của Sales và xóa schema sau khi chạy. Thay các giá trị viết hoa trong ví dụ bằng thông tin của môi trường kiểm thử.

```powershell
Set-Location .\services\order-service
$env:SALES_TEST_JDBC_URL = 'jdbc:postgresql://127.0.0.1:PORT/TEST_DB?user=TEST_USER&password=TEST_PASSWORD'
.\mvnw.cmd '-Dtest=DraftOrderIntegrationTests#demonstratesCashSaleThroughHttpApiWithSafeStockRetry' test
# Chạy cả bộ Sales với cùng database kiểm thử
.\mvnw.cmd test
Remove-Item Env:SALES_TEST_JDBC_URL
```

Đọc số bài chạy và số bài bỏ qua trong kết quả Maven. Các bài tích hợp PostgreSQL được bỏ qua nếu thiếu `SALES_TEST_JDBC_URL`.

### Kịch bản trình bày

| Bước | Yêu cầu | Kết quả mong đợi |
| --- | --- | --- |
| 1 | `POST /api/orders` với `Idempotency-Key` | HTTP 201. Header `Location` chứa đường dẫn của đơn `DRAFT`. |
| 2 | Thêm một sản phẩm rồi đổi số lượng từ 1 lên 2 | Đơn vẫn là `DRAFT`. Giá đã lưu là 12.500 VND và tổng tiền là 25.000 VND. |
| 3 | `POST /api/orders/{id}/confirm` | HTTP 204. Đơn chuyển sang `AWAITING_PAYMENT` sau khi nhận xác nhận giữ hàng. |
| 4 | `POST /api/orders/{id}/payments/cash` với khóa `demo-cash` | Ca thử đã thu tiền, sau đó Inventory trả lỗi chưa rõ kết quả. HTTP 503, đơn ở `PAID_PENDING_STOCK`, biên nhận trả HTTP 404. |
| 5 | Gửi lại yêu cầu thanh toán cùng khóa | HTTP 204. Xuất kho được xác nhận, đơn chuyển sang `COMPLETED` và chỉ có một sự kiện `OrderCompleted` ở trạng thái `PENDING`. Payment chỉ nhận một yêu cầu thu tiền. |
| 6 | Xem biên nhận và lịch sử | Biên nhận có hai đơn vị hàng và tổng 25.000 VND. Lịch sử có thao tác hoàn tất. Người của hộ khác nhận HTTP 404 khi yêu cầu biên nhận. |

### Truy vết yêu cầu Sales

| Yêu cầu | Phần triển khai | Bằng chứng hoặc phần còn thiếu |
| --- | --- | --- |
| FR-POS01 · Tạo đơn | `POST /api/orders` | Kiểm thử tạo đơn, gửi lặp và gửi đồng thời. |
| FR-POS02 · Tìm sản phẩm | Chưa có API tra cứu danh mục | Bộ kiểm thử cấp sản phẩm theo mã qua mock. |
| FR-POS03 · Chi tiết đơn | API thêm, đổi số lượng và xóa dòng | Kiểm thử PostgreSQL xác nhận tổng cập nhật và sửa đơn đã xác nhận bị từ chối. |
| FR-POS04 · Tính tiền và giảm giá | Người có quyền `sales.discount.manage` có thể đặt khoản giảm cố định trên từng dòng của đơn nháp trong cùng hộ kinh doanh. Sales nhân số lượng với đơn giá đã lưu, làm tròn từng dòng đến 2 chữ số bằng `HALF_UP`, rồi trừ giảm giá và cộng các dòng. | Kiểm thử quyền và phạm vi hộ kinh doanh, đặt và gỡ giảm giá, ghi lịch sử, làm tròn từng dòng, giữ khoản giảm khi đổi số lượng và chuyển đúng số tiền phải thu sang Payment. |
| FR-POS05 · Gắn khách hàng | Chưa triển khai | Chưa có ca nghiệm thu. |
| FR-POS06 · Xác nhận và giữ hàng | `POST /api/orders/{id}/confirm` | Kiểm thử đủ hàng, thiếu hàng và thử lại với Inventory mock. |
| FR-POS07 · Thanh toán | `POST /api/orders/{id}/payments/cash` | Tiền mặt kiểm thử với Payment mock. QR chưa triển khai. |
| FR-POS08 · Hoàn tất và biên nhận | Xác nhận xuất kho, tạo biên nhận, lưu sự kiện | Đã kiểm tra thử lại sau timeout và hoàn tác khi ghi outbox lỗi. Sự kiện chưa được chuyển tới Reporting. |
| FR-POS09 · Tra cứu đơn | `GET /api/orders`, API chi tiết và lịch sử theo mã đơn | Kiểm thử danh sách, lọc, phân trang, phân quyền và cô lập hộ kinh doanh. |
| FR-POS10 · Hủy đơn | `POST /api/orders/{id}/cancel` | Hủy đơn nháp chạy với PostgreSQL. Hủy đơn đã giữ hàng kiểm thử bằng Payment và Inventory mock. |
| FR-POS11 · Trả hàng và hoàn tiền | Chưa triển khai | Chưa có ca nghiệm thu. |

### API giảm giá từng dòng

Gửi `PUT /api/orders/{orderId}/items/{productId}/discount` với nội dung `{"amount":5000}` để đặt mức giảm 5.000 theo tiền tệ của đơn. Gửi `{"amount":0}` để gỡ giảm giá. API trả HTTP 204 khi thành công. Khoản giảm có tối đa 2 chữ số thập phân và không vượt quá thành tiền đã làm tròn của dòng.

Khi đổi số lượng, khoản giảm cố định được giữ nguyên. Nếu thành tiền mới thấp hơn khoản giảm, cần giảm hoặc gỡ khoản giảm trước khi đổi số lượng. Lịch sử ghi người thực hiện cùng mức giảm trước và sau.

### API danh sách đơn

Ví dụ: `GET /api/orders?orderNumber=POS-12&status=COMPLETED&createdFrom=2026-12-01T00:00:00Z&createdTo=2026-12-14T00:00:00Z&page=0&size=20`.

- `orderNumber` khớp tiền tố, không phân biệt hoa thường. `status` nhận một trạng thái đơn viết hoa.
- `createdFrom` và `createdTo` lọc theo lúc tạo đơn. Cận dưới được tính, cận trên được loại. Dùng thời điểm ISO 8601, với `Z` hoặc độ lệch múi giờ.
- `page` bắt đầu từ 0. `size` mặc định 20 và tối đa 100. Kết quả gồm `items`, `page`, `size` và `hasNext`, sắp xếp từ mới đến cũ.
- Quyền `sales.order.read.own` chỉ đọc đơn của người gọi. Quyền `sales.order.read.all` đọc được mọi đơn thuộc hộ kinh doanh trong phiên Auth.
## Bổ sung ngày 05/12/2026: toàn bộ stack và kịch bản end-to-end

Đầu vào: nhánh `feat/demo-seed-e2e` (gồm 20 nhánh chức năng trước đó và nhánh `feat/auth-staff-admin`). Môi trường: Windows 11, Docker Desktop, compose project riêng với cổng 13000/18080/15433.

| Kiểm tra | Kết quả |
| --- | --- |
| `docker compose -f compose.local.yaml up -d --build --wait` (PostgreSQL pgvector + 9 service + web) | PASS: tất cả container healthy |
| Maven `verify` từng service (Testcontainers `pgvector/pgvector:pg16`, Auth dùng H2) | PASS trên các nhánh tương ứng; Auth 34 test, BUILD SUCCESS sau khi gộp nhánh 3 |
| `node scripts/e2e-smoke.mjs` qua Gateway, tenant mới | PASS 12 bước: đăng ký và duyệt; nhân sự đổi mật khẩu + PIN + đăng nhập PIN; sản phẩm (SKU trùng 409, Thu ngân 403); nhập kho idempotent, xuất vượt tồn 409, cảnh báo ngưỡng; đơn 70.200 đ (giảm 10 %, vượt chính sách 403, tổng lệch 409), giữ 3 Coca; QR giả lập → COMPLETED, tồn 18 → 15; báo cáo 70.200 trong ≤ 90 s; trả 1 lon → hoàn 9.000 (trả vượt 409, Thu ngân duyệt 403), kho nhận → tồn 16, đơn PARTIALLY_RETURNED, báo cáo thuần 61.200; tiền mặt thiếu 400, hủy đơn Thu ngân 403, Chủ hộ hủy giải phóng giữ hàng, hủy đơn đã trả tiền 409; lịch sử theo quyền; tra cứu + hỏi đáp luật ANSWERED có 3 trích dẫn, câu ngoài phạm vi OUT_OF_SCOPE; khóa nhân viên → 403 ACCOUNT_LOCKED |
| `node scripts/seed-demo.mjs` chạy 2 lần | PASS: lần 1 tạo 3 nhân sự, 5 danh mục, 30 sản phẩm, 30 phiếu nhập; lần 2 không tạo thêm gì |
| `cd web && npm run lint && npm run build` sau khi gộp nhánh 3 | PASS |

Chưa kiểm chứng: CI job `e2e` trên GitHub Actions (build 9 image Maven trên runner, giới hạn 60 phút); hành vi khi có `LLM_API_KEY` thật (e2e chạy với trả lời mẫu); kiểm thử trình duyệt tự động (chỉ kiểm tay trên các nhánh).

## Bổ sung ngày 06/12/2026: nhánh 6 `feat/customer-profiles` (hồ sơ khách hàng)

Đầu vào: nhánh `feat/demo-seed-e2e` + `customer-service` hoàn chỉnh. Môi trường: Windows 11, Docker Desktop, compose project `ragpos_cust` (cổng 28080/25433, không dựng web).

| Kiểm tra | Kết quả |
| --- | --- |
| Maven `verify` `customer-service` (Testcontainers `pgvector/pgvector:pg16` + `03_customer.sql`) | PASS: 8 test (`CustomerApiIntegrationTest` 7: tạo/chuẩn hóa, chặn tên trống và số/email sai, trùng số 409 chỉ trong tenant, tìm theo tên/số/email và tra đúng số, Thu ngân 403 và tenant khác 404, sửa + ngừng giao dịch, tra cứu nội bộ cần token + tenant) |
| Maven `verify` `order-service` (không đổi mã, kiểm hợp đồng `PUT /api/orders/{id}/customer`) | PASS: 23 test |
| `cd web && npm run lint && npm run build` | PASS, có route `/customers` |
| `node scripts/e2e-smoke.mjs` qua Gateway, tenant mới | PASS 13 bước; bước mới [04]: tạo khách (số có khoảng trắng được chuẩn hóa), trùng số 409 `PHONE_EXISTS`, số sai 400 `INVALID_PHONE`, Thu ngân tra theo `?phone=` và `?q=`, Thu ngân tạo khách 403; bước [06]: gắn khách không tồn tại 400 `CUSTOMER_NOT_FOUND`, gắn khách thật → `customerId` trên đơn; bước [11]: chi tiết đơn giữ `customerId` và mốc `CUSTOMER_SET` |
| `node scripts/seed-demo.mjs` chạy 2 lần | PASS: lần 1 thêm 4 khách hàng demo, lần 2 "0 khách hàng mới" |

Chưa kiểm chứng: màn `/customers` và ô chọn khách ở Bán lẻ chỉ qua lint/build, chưa bấm thử trên trình duyệt với stack thật.
