# Thêm cơ sở dữ liệu Word vào dự án RagPOS đã clone

Bản tích hợp này dùng đúng dự án `RagPOS.zip` gồm Next.js và Spring Boot. Không chép nguyên bộ `RagPOS_Database_Starter` trước đây vào root dự án: bộ đó là dự án database độc lập, khác cách khởi động của RagPOS hiện tại.

## 1. Chuẩn bị thư mục làm việc

Tải ZIP sản phẩm tích hợp được cung cấp trong cuộc trò chuyện về máy rồi giải nén ở một thư mục tạm. Thư mục dự án bên trong tên `RagPOS`, có `compose.yaml`, `compose.local.yaml`, `web`, `services`, `infra` và `scripts`.

Mở **bản clone GitHub đang có** bằng VS Code → File → Open Folder. Ví dụ vị trí lưu cố định: `D:\Projects\RagPOS`. Mở Terminal → New Terminal, kiểm tra:

```powershell
git status
git remote -v
```

Remote `origin` phải đúng repository của bạn. Nếu báo `not a git repository`, terminal đang ở sai thư mục: mở lại thư mục clone có `.git`, không khởi tạo Git mới trong thư mục giải nén.

Commit hoặc sao lưu thay đổi cục bộ đang có trước khi chép bản tích hợp. Khi working tree sạch, tạo nhánh cập nhật theo [hướng dẫn GitHub](HUONG_DAN_PUSH_GITHUB.md). Không dùng reset hoặc xóa thư mục để bỏ qua thay đổi chưa lưu.

## 2. Chép bản tích hợp

Chọn **nội dung bên trong** thư mục `RagPOS` vừa giải nén và chép vào thư mục clone. Chọn **Replace the files in the destination / Thay thế các tệp trùng tên**.

Giữ `.git`, `.env` cloud và `.env.local-db` riêng nếu đã có. Gói bàn giao không chứa lịch sử `.git` hoặc các file môi trường có mật khẩu. File mới `compose.local.yaml` nằm cùng cấp với `compose.yaml`; không tạo lồng `RagPOS\RagPOS` và không thêm `docker-compose.yml` của bộ Starter cũ vào root.

Sau khi chép, cần có:

```text
RagPOS/
├── compose.yaml
├── compose.local.yaml
├── infra/postgres/bootstrap.psql
├── infra/postgres/sql/
├── infra/postgres/checks/
├── scripts/start-local.ps1
├── scripts/start-local.sh
├── web/
└── services/
```

Bản tích hợp cập nhật cấu hình datasource theo service và tắt Flyway Inventory cũ mặc định. Không sửa hoặc xóa nội dung migration V1 cũ đã từng dùng trên cloud, vì Flyway lưu checksum của migration.

## 3. Chạy local trên Windows

Cài Docker Desktop, hoàn tất WSL 2 nếu trình cài yêu cầu và mở Docker Desktop ở chế độ Linux containers. Kiểm tra:

```powershell
docker version
docker compose version
```

Tại thư mục gốc `RagPOS`, chạy:

```powershell
.\scripts\start-local.ps1
```

Script tạo `.env.local-db` khi chưa có. Mật khẩu PostgreSQL quản trị, mật khẩu riêng của các service, Neo4j và JWT được tạo trên máy bạn. Không cần tài khoản Neon/Aura để kiểm tra bộ local. `.env` cloud cũ không bị dùng thay cho file local.

Lần đầu cần tải image và thư viện nên có thể lâu hơn các lần sau. Khi hoàn tất, mở <http://localhost:3000>. `APP_ENV=test` hiển thị dashboard trạng thái sáu backend; các backend SQL dùng database riêng.

Giao diện `APP_ENV=local` vẫn là demo: giỏ hàng, sản phẩm, đơn và báo cáo hiện dùng bộ nhớ phía giao diện; đăng nhập nghiệp vụ chưa nối Auth. Thêm schema và kết nối backend không tự tạo API hoặc làm dữ liệu demo lưu xuống database.

## 4. Cách chạy thủ công nếu PowerShell chặn script

Không cần đổi chính sách thực thi toàn máy. Nếu chưa có `.env.local-db`, sao chép mẫu local và mở bằng Notepad:

```powershell
Copy-Item .env.example .env.local-db
notepad .env.local-db
```

Điền các trường mật khẩu còn trống bằng giá trị riêng dài ít nhất 20 ký tự, khó đoán; giữ `APP_ENV=test` để kiểm tra khởi động. Danh sách đầy đủ ở [environment.md](environment.md). Nếu file đã có, giữ và kiểm tra cấu hình thay vì chép đè.

Sau đó chạy lần lượt:

```powershell
docker compose --env-file .env.local-db -f compose.local.yaml config --quiet
docker compose --env-file .env.local-db -f compose.local.yaml up --build -d --wait
docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/verify.psql
docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/smoke.psql
```

Trên macOS/Linux, có thể dùng `bash ./scripts/start-local.sh` để tạo cấu hình và chạy các bước tương ứng.

## 5. Mở và xem các bảng

Mở `psql` trong container:

```powershell
docker compose --env-file .env.local-db -f compose.local.yaml exec postgres psql -U postgres -d postgres
```

Chạy bên trong `psql`:

```text
\l
\c inventory_db
\dt
\d inventory_balances
\q
```

Hoặc dùng pgAdmin/DBeaver:

| Trường | Giá trị local mặc định |
| --- | --- |
| Host | `127.0.0.1` |
| Port | `5433`, hoặc `POSTGRES_PORT` trong `.env.local-db` |
| Database | Ví dụ `inventory_db` |
| User quản trị | `postgres` |
| Password quản trị | `POSTGRES_PASSWORD` trong `.env.local-db` trên máy bạn |

Mỗi service dùng role riêng; ví dụ Order dùng `ragpos_sales_app`, database `sales_db`, mật khẩu `SALES_DB_PASSWORD`. Không dùng một tài khoản chung cho toàn bộ backend.

## 6. Xử lý lỗi thường gặp

### Cổng đã được sử dụng

Dừng bộ đang chiếm cổng hoặc đổi biến cổng host trong `.env.local-db`, chẳng hạn `WEB_PORT=3001`, `GATEWAY_PORT=8086`, `POSTGRES_PORT=5434`. Nếu đổi Gateway, cập nhật `NEXT_PUBLIC_API_BASE_URL=http://localhost:8086` cho địa chỉ trên trình duyệt. Mạng nội bộ Docker vẫn dùng tên service và cổng container cố định.

Sau khi sửa, chạy lại lệnh `up` local. Bảng các tên biến cổng ở [environment.md](environment.md).

### Thiếu biến môi trường

Lệnh local phải có `--env-file .env.local-db -f compose.local.yaml`. Lệnh `docker compose up` mặc định chọn `compose.yaml` cloud, yêu cầu bộ biến Neon/Aura khác.

### Container unhealthy hoặc backend không kết nối được database

Xem lỗi cụ thể:

```powershell
docker compose --env-file .env.local-db -f compose.local.yaml ps
docker compose --env-file .env.local-db -f compose.local.yaml logs --tail=150 postgres inventory-service rag-service
```

Các bước tạo SQL chỉ được PostgreSQL entrypoint tự chạy khi volume trống. Bootstrap có dấu phiên bản để chạy lại phần chưa hoàn thành; schema không rỗng nhưng không đúng baseline sẽ bị từ chối. Giữ dữ liệu, đọc lỗi và lập migration phù hợp; không xóa volume để bỏ qua lỗi không tương thích.

Thay mật khẩu trong `.env.local-db` không tự đổi mật khẩu đã lưu trong PostgreSQL/Neo4j của volume cũ. Khi cần đổi mật khẩu, thực hiện đổi trong hệ quản trị tương ứng rồi cập nhật file cấu hình cùng lúc.

### Sửa file tạo bảng nhưng database không đổi

File khởi tạo không phải công cụ cập nhật schema đang có dữ liệu. Sau khi baseline đã dùng chung, tạo migration có thứ tự, kiểm tra trên bản sao và ghi phiên bản; xem [database.md](database.md).

## 7. Sao lưu và thử khôi phục

Ví dụ sao lưu Sales ở định dạng PostgreSQL custom. Tạo file trong container rồi chép ra để tránh chuyển hướng dữ liệu nhị phân bằng PowerShell cũ:

```powershell
New-Item -ItemType Directory -Force backups | Out-Null
docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres pg_dump -U postgres -d sales_db -Fc -f /tmp/sales_db.dump
docker compose --env-file .env.local-db -f compose.local.yaml cp postgres:/tmp/sales_db.dump .\backups\sales_db.dump
```

Sao lưu riêng từng database cần giữ. Một lệnh pg_dump không tạo ảnh chụp đồng thời cho tất cả microservice; quy trình sao lưu toàn hệ thống cần thống nhất thời điểm ghi và đối chiếu giữa các dịch vụ.

Thử khôi phục vào database **mới**, không ghi đè `sales_db`:

```powershell
docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres createdb -U postgres sales_restore
docker compose --env-file .env.local-db -f compose.local.yaml cp .\backups\sales_db.dump postgres:/tmp/sales_db.dump
docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres pg_restore -U postgres --no-owner --exit-on-error -d sales_restore /tmp/sales_db.dump
```

Nếu tên `sales_restore` đã tồn tại, chọn tên khác. Kiểm tra dữ liệu trong database thử trước khi lập kế hoạch phục hồi. Bản dump chứa dữ liệu riêng, không đưa lên GitHub.

## 8. Dừng và làm tiếp

```powershell
docker compose --env-file .env.local-db -f compose.local.yaml stop
```

Lệnh này giữ dữ liệu. Mở lại bằng `up -d --wait` với đúng hai cờ file môi trường và Compose. Không dùng `down -v` trừ khi chủ động xóa dữ liệu và đã có bản sao cần thiết.

Sau khi chạy và kiểm tra xong, làm theo [HUONG_DAN_PUSH_GITHUB.md](HUONG_DAN_PUSH_GITHUB.md) để commit và push vào repository cũ. Mã được lưu trong thư mục clone và GitHub; dữ liệu PostgreSQL/Neo4j nằm trong Docker volume hoặc dịch vụ cloud tương ứng.
