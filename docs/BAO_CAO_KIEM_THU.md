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
