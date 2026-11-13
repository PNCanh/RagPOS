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
