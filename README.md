# RagPOS

Dự án gồm Next.js, sáu backend Spring Boot, PostgreSQL và Neo4j. Bản này tích hợp cơ sở dữ liệu theo phần 5.1–5.2 của tài liệu Word vào đúng dự án `RagPOS.zip`; giữ riêng cấu hình local và cấu hình dịch vụ cloud.

## Chạy local lần đầu

Cài và mở Docker Desktop ở chế độ Linux containers. Mở thư mục `RagPOS` bằng VS Code; terminal phải nằm tại thư mục có `compose.local.yaml`.

Windows PowerShell:

```powershell
.\scripts\start-local.ps1
```

macOS/Linux:

```bash
bash ./scripts/start-local.sh
```

Script tạo file cấu hình riêng `.env.local-db` với mật khẩu ngẫu nhiên nếu chưa có, build và chạy PostgreSQL, Neo4j, các backend và web, rồi chạy kiểm tra SQL. File `.env` cloud sẵn có được giữ riêng. Hướng dẫn từng bước và cách chạy thủ công: [docs/HUONG_DAN_TICH_HOP_CSDL.md](docs/HUONG_DAN_TICH_HOP_CSDL.md).

Mở <http://localhost:3000>. Cấu hình local mặc định `APP_ENV=test` hiển thị trạng thái dịch vụ. `APP_ENV=local` hiển thị giao diện demo hiện có; thao tác trên giao diện vẫn dùng dữ liệu trong bộ nhớ và chưa lưu xuống PostgreSQL. Đăng nhập nghiệp vụ, API bán hàng, thanh toán và đồng bộ dữ liệu demo với SQL chưa được triển khai trong mã nguồn đầu vào.

## Dịch vụ và cổng mặc định

| Thành phần | Cổng container | Địa chỉ trên máy local |
| --- | ---: | --- |
| Web | 3000 | http://localhost:3000 |
| API Gateway | 8080 | http://localhost:8080 |
| Authentication | 8081 | http://localhost:8081 |
| Inventory | 8082 | http://localhost:8082 |
| Order | 8083 | http://localhost:8083 |
| RAG | 8084 | http://localhost:8084 |
| Report | 8085 | http://localhost:8085 |
| PostgreSQL | 5432 | `127.0.0.1:5433` |
| Neo4j Browser | 7474 | http://localhost:7474 |
| Neo4j Bolt | 7687 | `bolt://localhost:7687` |

Local chỉ mở các cổng trên loopback. Có thể đổi cổng host bằng `.env.local-db`; cổng giữa các container không đổi. Xem [biến môi trường](docs/environment.md).

## Cấu trúc repository

```text
RagPOS/
|-- web/                         Next.js và dữ liệu giao diện demo
|-- services/                    Gateway và năm backend nghiệp vụ/AI
|-- infra/
|   |-- postgres/                Bootstrap, SQL Word và kiểm tra cơ sở dữ liệu
|   `-- neo4j/init.cypher         Ràng buộc và dữ liệu đồ thị khởi tạo hiện có
|-- scripts/start-local.*         Lệnh bắt đầu cho local
|-- compose.local.yaml           Bộ local: PostgreSQL + Neo4j + ứng dụng
|-- compose.yaml                 Bộ kết nối PostgreSQL/Neo4j bên ngoài
|-- Dockerfile                   Image tập hợp artifact web/JAR
`-- docs/                        Hướng dẫn tích hợp, dữ liệu và GitHub
```

## Quyền sở hữu dữ liệu

| Backend trong repository | Nguồn dữ liệu được cấu hình |
| --- | --- |
| `authentication-service` | `auth_db` |
| `inventory-service` | `inventory_db` |
| `order-service` | `sales_db` |
| `report-service` | `reporting_db` |
| `rag-service` | `knowledge_db` cho hội thoại SQL và Neo4j cho đồ thị |

Có thêm `product_db`, `customer_db`, `payment_db` theo Word; repository hiện chưa có backend riêng cho ba database này. Bộ SQL có 44 bảng nghiệp vụ, gồm hai bảng hội thoại tùy chọn đã bật, và 7 bản bảng hạ tầng cục bộ: tổng 51 bảng `public` trong 8 database. `ragpos_meta` lưu dấu phiên bản, được đếm riêng. Xem [thiết kế database](docs/database.md).

`infra/postgres/bootstrap.psql` là nơi khởi tạo schema Word. Migration Inventory cũ `V1__initial_schema.sql` được giữ nguyên để bảo toàn lịch sử; Flyway cũ bị tắt mặc định trong cấu hình tích hợp. Không chạy song song hai bộ tạo schema và không bật Flyway cũ trên database Word.

## Lệnh local thường dùng

Mọi lệnh sau chạy ở thư mục gốc `RagPOS`:

```powershell
# Kiểm tra cấu hình mà không in mật khẩu
 docker compose --env-file .env.local-db -f compose.local.yaml config --quiet

# Mở lại, giữ dữ liệu
 docker compose --env-file .env.local-db -f compose.local.yaml up -d --wait

# Xem trạng thái và lỗi
 docker compose --env-file .env.local-db -f compose.local.yaml ps
 docker compose --env-file .env.local-db -f compose.local.yaml logs --tail=100 postgres inventory-service rag-service

# Kiểm tra lại SQL
 docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/verify.psql
 docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/smoke.psql

# Dừng nhưng giữ Docker volume
 docker compose --env-file .env.local-db -f compose.local.yaml stop
```

Đổi `APP_ENV` trong `.env.local-db` rồi tạo lại web để nạp cấu hình mới:

```powershell
docker compose --env-file .env.local-db -f compose.local.yaml up -d --force-recreate web
```

`restart` đơn thuần không nạp lại file môi trường. Không dùng `down -v` như cách sửa lỗi: tùy chọn đó xóa dữ liệu local.

## Kết nối Neon và Neo4j cloud

`compose.yaml` vẫn dành cho PostgreSQL và Neo4j bên ngoài. Cấu hình mới cần JDBC URL, username và password riêng cho từng service, không còn gán tất cả vào một `neondb` dùng chung. Database cloud phải được tạo và khởi tạo rõ ràng trước khi chạy ứng dụng; không có tự chuyển dữ liệu từ schema cũ.

Nếu chưa có `.env`, sao chép `cloud.env.example` thành `.env` rồi điền thông tin đã chuẩn bị. Nếu `.env` đã có, cập nhật các trường mới theo [docs/environment.md](docs/environment.md) và giữ bí mật hiện có; không chép đè bằng mẫu trống. Sau đó:

```powershell
docker compose --env-file .env -f compose.yaml config --quiet
docker compose --env-file .env -f compose.yaml up --build -d --wait
```

Chỉ dùng một bộ local hoặc cloud trên cùng các cổng host tại một thời điểm, hoặc đổi cổng để tránh trùng. Hướng dẫn chuẩn bị database cloud và giới hạn quyền admin ở [docs/database.md](docs/database.md).

## Phát triển frontend ngoài Docker

`npm run dev` chỉ chạy Next.js; backend vẫn cần chạy riêng. Nếu web Docker đang chiếm cổng 3000, dừng riêng web trước:

```powershell
docker compose --env-file .env.local-db -f compose.local.yaml stop web
cd web
npm.cmd ci
$env:APP_ENV="local"
$env:NEXT_PUBLIC_API_BASE_URL="http://localhost:8080"
npm.cmd run dev
```

Dùng `npm.cmd` trên Windows nếu PowerShell chặn lệnh `npm`. Có thể lưu cấu hình Next.js ở `web/.env.local` đã được Git bỏ qua; Next.js chạy trực tiếp không tự đọc file môi trường ở thư mục cha. Kiểm tra frontend bằng `npm.cmd run build` và `npm.cmd run lint`.

## Build riêng

Build toàn bộ bộ local:

```powershell
docker compose --env-file .env.local-db -f compose.local.yaml build
```

Build một service:

```powershell
docker build -t ragpos-inventory-service services/inventory-service
```

Hoặc dùng Dockerfile backend chung:

```powershell
docker build -f services/Dockerfile --build-arg SERVICE_NAME=inventory-service -t ragpos-inventory-service .
```

Build frontend riêng:

```powershell
docker build -f web/Dockerfile -t ragpos-web web
```

Root Dockerfile có thể build image phân phối chứa artifact web và tất cả JAR bằng `docker build -t ragpos-full .`; image này tập hợp kết quả build, không thay thế Compose để chạy các dịch vụ.

## Tài liệu tiếp theo

- [Tích hợp vào bản clone, chạy Windows và sao lưu](docs/HUONG_DAN_TICH_HOP_CSDL.md).
- [Commit/push vào repository GitHub đã có](docs/HUONG_DAN_PUSH_GITHUB.md).
- [Schema, quyết định triển khai và giới hạn nghiệp vụ](docs/database.md).
- [Báo cáo kiểm thử thực tế](docs/BAO_CAO_KIEM_THU.md).
- [Quy ước code và kiến trúc](docs/conventions-and-architecture.md).

Các endpoint `/actuator/health/readiness` phục vụ kiểm tra hạ tầng. `/api/inventory/status` qua Gateway chỉ kiểm tra định tuyến/trạng thái, chưa phải API thao tác tồn kho. Chi tiết các phần đã kiểm thử và phần chưa triển khai nằm trong báo cáo đi kèm.
