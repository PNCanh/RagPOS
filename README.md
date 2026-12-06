# RagPOS

Hệ thống bán hàng (POS) cho hộ kinh doanh theo tài liệu đặc tả SE214 nhóm 9: Next.js cho giao diện, chín backend Spring Boot (API Gateway, Authentication, Product, Customer, Inventory, Order/Sales, Payment, Report, KnowledgeGraph/RAG) và PostgreSQL với extension pgvector. Toàn bộ chạy local bằng Docker Compose; không yêu cầu dịch vụ cloud.

Các quyết định kỹ thuật và nghiệp vụ đã chốt so với SRS nằm ở [docs/decisions.md](docs/decisions.md).

## Chạy local lần đầu

Cài và mở Docker Desktop (Linux containers, khuyến nghị cấp 8 GB RAM). Mở thư mục `RagPOS`; terminal nằm tại thư mục có `compose.local.yaml`.

Windows PowerShell:

```powershell
.\scripts\start-local.ps1
```

macOS/Linux:

```bash
bash ./scripts/start-local.sh
```

Script tạo file cấu hình riêng `.env.local-db` với mật khẩu ngẫu nhiên nếu chưa có, build và chạy PostgreSQL, chín backend và web, rồi chạy kiểm tra SQL. Lần build đầu tải Maven dependency nên mất vài phút.

Mở <http://localhost:3000>. Đăng nhập Admin hệ thống bằng `admin@ragpos.local` và mật khẩu `BOOTSTRAP_ADMIN_PASSWORD` trong `.env.local-db`. Chủ hộ đăng ký tại `/register`; Admin phê duyệt hộ kinh doanh rồi Chủ hộ đăng nhập, tạo nhân viên, sản phẩm và bắt đầu bán.

`APP_ENV=test` trong `.env.local-db` đổi trang chủ thành bảng trạng thái readiness của các service; `APP_ENV=local` hiển thị màn hình đăng nhập.

## Dịch vụ và cổng mặc định

| Thành phần | Cổng container | Địa chỉ trên máy local | Database |
| --- | ---: | --- | --- |
| Web | 3000 | http://localhost:3000 | |
| API Gateway | 8080 | http://localhost:8080 | |
| Authentication | 8081 | http://localhost:8081 | `auth_db` |
| Inventory | 8082 | http://localhost:8082 | `inventory_db` |
| Order (Sales) | 8083 | http://localhost:8083 | `sales_db` |
| RAG (KnowledgeGraph) | 8084 | http://localhost:8084 | `knowledge_db` |
| Report | 8085 | http://localhost:8085 | `reporting_db` |
| Product | 8086 | http://localhost:8086 | `product_db` |
| Customer | 8087 | http://localhost:8087 | `customer_db` |
| Payment | 8088 | http://localhost:8088 | `payment_db` |
| PostgreSQL (pgvector) | 5432 | `127.0.0.1:5433` | 8 database |

Local chỉ mở các cổng trên loopback. Đổi cổng host bằng `.env.local-db`; cổng giữa các container không đổi. Xem [biến môi trường](docs/environment.md).

Web gọi API cùng origin qua `/api/*`; `web/proxy.ts` chuyển tiếp tới Gateway (`API_BASE_URL`), nên cookie phiên HttpOnly hoạt động mà không cần CORS. Gateway định tuyến theo tiền tố `/api/<domain>/**` tới từng service; đường `/internal/**` giữa các service không đi qua Gateway.

## Cấu trúc repository

```text
RagPOS/
|-- web/                         Next.js: app/ (route), features/ (màn hình + gọi API), components/, lib/api.ts
|-- services/
|   |-- ragpos-common/           Thư viện chung: xác thực JWT, lỗi chuẩn, idempotency, outbox
|   |-- api-gateway/             Spring Cloud Gateway
|   |-- authentication-service/  Đăng ký, đăng nhập, PIN, khôi phục, hỗ trợ nhân viên
|   |-- product-service/         Danh mục và sản phẩm
|   |-- customer-service/        Hồ sơ khách hàng
|   |-- inventory-service/       Tồn kho, giữ hàng, kiểm kê
|   |-- order-service/           Đơn hàng, trả hàng (Sales)
|   |-- payment-service/         Thanh toán tiền mặt / QR, hoàn tiền
|   |-- report-service/          Báo cáo doanh thu
|   |-- rag-service/             Tra cứu luật và trợ lý hỏi đáp
|   `-- Dockerfile               Dockerfile chung (build context là gốc repo, ARG SERVICE_NAME)
|-- infra/postgres/              bootstrap.psql, sql/ (baseline 8 DB), migrations/<db>/, checks/
|-- scripts/start-local.*        Lệnh bắt đầu cho local
|-- compose.local.yaml           Bộ local: PostgreSQL + 9 service + web
|-- compose.yaml                 Bộ kết nối PostgreSQL bên ngoài (Neon)
|-- Dockerfile                   Image tập hợp artifact web/JAR
`-- docs/                        Quyết định, thiết kế database, hướng dẫn
```

## Database

Schema do `infra/postgres/bootstrap.psql` khởi tạo (44 bảng nghiệp vụ + bảng hạ tầng `operation_requests`, `outbox_events`, `inbox_events`). Thay đổi sau baseline nằm trong `infra/postgres/migrations/<db>/`, được `initdb/10-ragpos.sh` áp dụng khi tạo volume mới; với volume đã có xem [migrations/README.md](infra/postgres/migrations/README.md). Mỗi service chỉ truy cập database của mình với role riêng. Xem [thiết kế database](docs/database.md).

## Lệnh local thường dùng

```powershell
# Kiểm tra cấu hình mà không in mật khẩu
docker compose --env-file .env.local-db -f compose.local.yaml config --quiet

# Mở lại, giữ dữ liệu
docker compose --env-file .env.local-db -f compose.local.yaml up -d --wait

# Xem trạng thái và log
docker compose --env-file .env.local-db -f compose.local.yaml ps
docker compose --env-file .env.local-db -f compose.local.yaml logs --tail=100 order-service payment-service

# Kiểm tra lại SQL
docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/verify.psql
docker compose --env-file .env.local-db -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/smoke.psql

# Dừng nhưng giữ Docker volume
docker compose --env-file .env.local-db -f compose.local.yaml stop
```

Đổi biến trong `.env.local-db` rồi `up -d --force-recreate <service>` để nạp cấu hình mới. Không dùng `down -v` như cách sửa lỗi: tùy chọn đó xóa dữ liệu local.

### Biến tùy chọn

| Biến | Ý nghĩa |
| --- | --- |
| `LLM_API_KEY`, `LLM_BASE_URL`, `LLM_CHAT_MODEL`, `LLM_EMBEDDING_MODEL` | API tương thích OpenAI cho trợ lý luật (OpenAI mặc định; Gemini dùng `LLM_BASE_URL=https://generativelanguage.googleapis.com/v1beta/openai`, `LLM_EMBEDDINGS_PATH=/embeddings` và `LLM_CHAT_PATH=/chat/completions`). Bỏ trống thì trợ lý chỉ tìm kiếm toàn văn (bỏ dấu) và ghép câu trả lời mẫu từ điều khoản tìm được, vẫn kèm trích dẫn. Kho văn bản demo nằm trong `services/rag-service/src/main/resources/legal-seed/` và được nạp khi service khởi động; Admin hệ thống nạp lại bằng `POST /api/law/admin/reingest`. |
| `PAYMENT_MOCK_ENABLED` | `true` bật nhà cung cấp QR giả lập và nút "Giả lập khách đã thanh toán". |
| `INTERNAL_AUTH_SECRET` | Bí mật dùng giữa các service (header `X-Internal-Token`). |

## Dữ liệu demo và kiểm thử end-to-end

Hai kịch bản Node (không cần cài thêm package, Node 20+) chạy qua Gateway nên mọi quy tắc của các service đều được áp dụng. Mặc định đọc `.env.local-db` để lấy `GATEWAY_PORT` và `BOOTSTRAP_ADMIN_PASSWORD`; truyền `--base-url`, `--env-file` hoặc `--admin-password` khi cần.

```powershell
# Tạo hộ kinh doanh demo "Tạp hóa Hoa Mai": Chủ hộ, Quản lý, Thu ngân, Nhân viên kho (đã đổi mật khẩu, có PIN), 5 danh mục, 30 sản phẩm có tồn đầu kỳ và ngưỡng cảnh báo, chính sách giảm giá 20%. Chạy lại không tạo trùng.
node scripts/seed-demo.mjs

# Kiểm thử end-to-end trên một tenant mới mỗi lần chạy: đăng ký → Admin duyệt → nhân sự + PIN → sản phẩm → nhập/xuất kho → đơn, giảm giá, giữ hàng → QR giả lập → báo cáo → trả hàng, hoàn tiền, nhận hàng về kho → tiền mặt, hủy đơn → lịch sử → hỏi đáp luật → khóa nhân sự. In PASS/FAIL, exit code 1 khi lỗi.
node scripts/e2e-smoke.mjs
```

Tài khoản demo sau khi seed (Admin hệ thống vẫn là `admin@ragpos.local`):

| Vai trò | Đăng nhập | Mật khẩu | PIN |
| --- | --- | --- | --- |
| Chủ hộ | `owner.hoa@example.com` | `Owner@12345` | |
| Quản lý | `manager.lan@example.com` | `Manager@12345` | `123456` |
| Thu ngân | `cashier.minh@example.com` | `Cashier@12345` | `234567` |
| Nhân viên kho | `warehouse.tuan@example.com` | `Warehouse@12345` | `345678` |

CI job `e2e` (`.github/workflows/verify.yml`) dựng toàn bộ compose từ `.env.example` rồi chạy `scripts/e2e-smoke.mjs`. Kịch bản không đi qua hồ sơ khách hàng, kiểm kê và điều chỉnh tồn vì các chức năng đó chưa có trong mã nguồn (xem [docs/traceability.md](docs/traceability.md)).

## Phát triển ngoài Docker

Backend cần JDK 21. Cài thư viện chung trước, rồi chạy service:

```powershell
bash services/ragpos-common/mvnw -f services/ragpos-common/pom.xml install -DskipTests
bash services/order-service/mvnw -f services/order-service/pom.xml verify
```

Không có JDK 21 thì build/test trong container: `docker run --rm -v ${PWD}/services:/w -v ragpos-m2:/root/.m2 -w /w maven:3.9-eclipse-temurin-21-alpine sh -c "mvn -f ragpos-common/pom.xml -q install && mvn -f order-service/pom.xml verify"`.

Frontend:

```powershell
docker compose --env-file .env.local-db -f compose.local.yaml stop web
cd web
npm.cmd ci
$env:APP_ENV="local"
$env:API_BASE_URL="http://localhost:8080"
npm.cmd run dev
```

`API_BASE_URL` là địa chỉ Gateway mà `web/proxy.ts` chuyển tiếp `/api/*` tới. Kiểm tra bằng `npm.cmd run build` và `npm.cmd run lint`.

## Build riêng

```powershell
# Toàn bộ bộ local
docker compose --env-file .env.local-db -f compose.local.yaml build

# Một service (context là gốc repo)
docker build -f services/Dockerfile --build-arg SERVICE_NAME=order-service -t ragpos-order-service .

# Frontend
docker build -f web/Dockerfile -t ragpos-web web
```

## Kết nối PostgreSQL bên ngoài (Neon)

`compose.yaml` dùng database bên ngoài có sẵn extension pgvector. Sao chép `cloud.env.example` thành `.env`, điền JDBC URL/role cho tám database, chạy `bootstrap.psql` và các migration trước, rồi:

```powershell
docker compose --env-file .env -f compose.yaml config --quiet
docker compose --env-file .env -f compose.yaml up --build -d --wait
```

## Tài liệu tiếp theo

- [Quyết định kỹ thuật và nghiệp vụ](docs/decisions.md)
- [Schema và giới hạn nghiệp vụ](docs/database.md)
- [Tích hợp vào bản clone, chạy Windows và sao lưu](docs/HUONG_DAN_TICH_HOP_CSDL.md)
- [Commit/push vào repository GitHub](docs/HUONG_DAN_PUSH_GITHUB.md)
- [Ma trận truy vết SRS → API → kiểm thử](docs/traceability.md)
- [Báo cáo kiểm thử](docs/BAO_CAO_KIEM_THU.md)
- [Quy ước code và kiến trúc](docs/conventions-and-architecture.md)
