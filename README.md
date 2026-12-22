# RagPOS

Hệ thống bán hàng (POS) cho hộ kinh doanh theo tài liệu đặc tả SE214 nhóm 9: Next.js cho giao diện, chín backend Spring Boot (API Gateway, Authentication, Product, Customer, Inventory, Order/Sales, Payment, Report, KnowledgeGraph/RAG) và PostgreSQL với extension pgvector. Toàn bộ chạy local bằng Docker Compose; không yêu cầu dịch vụ cloud.

Các quyết định kỹ thuật và nghiệp vụ đã chốt so với SRS nằm ở [docs/decisions.md](docs/decisions.md).

## Khởi động dự án

### Cần chuẩn bị (chỉ làm một lần)

1. Cài **Docker Desktop**: <https://www.docker.com/products/docker-desktop/>. Máy nên có từ 8 GB RAM.
2. Cài **Node.js 20+**: <https://nodejs.org/>. Script dùng Node để nạp dữ liệu demo.
3. Tải mã nguồn RagPOS về máy (thư mục `RagPOS`).

### Khởi động lần đầu

1. Mở **Docker Desktop** và đợi đến khi nó báo đang chạy (*Engine running*).
2. Mở thư mục `RagPOS` trong File Explorer, bấm vào thanh địa chỉ ở trên cùng, gõ `cmd` rồi nhấn Enter. Một cửa sổ **Command Prompt** (nền đen) sẽ mở ra, đã đứng sẵn trong thư mục này.
3. Dán lệnh sau vào cửa sổ đó rồi nhấn Enter:

   ```bat
   powershell -ExecutionPolicy Bypass -File scripts\start-local.ps1
   ```

4. Đợi. Lần đầu (chưa có file `.env` hoặc chưa có image) script tự chạy chế độ **đầy đủ**: dựng mọi image, khởi tạo database, rồi nạp dữ liệu demo (hộ "Tạp hóa Hoa Mai", nhân viên, 10 sản phẩm bánh kẹo, khách hàng và 15 đơn đã bán; tài khoản demo in ra cuối lệnh). Mất khoảng **10–20 phút**. Khi xong, màn hình hiện:

   ```text
   RagPOS is running: http://localhost:3000
   Admin login: admin@ragpos.local / Admin@xxxxxxxxxxxx
   ```

   Hãy ghi lại mật khẩu Admin. Nếu quên, mở file `.env` trong thư mục `RagPOS` và xem dòng `BOOTSTRAP_ADMIN_PASSWORD`.

5. Mở trình duyệt, vào <http://localhost:3000>.

**Bắt đầu sử dụng:** đăng nhập bằng một tài khoản demo vừa in ra (ví dụ Chủ hộ `owner.hoa@example.com`), hoặc tạo hộ mới: Chủ hộ kinh doanh đăng ký tại trang **Đăng ký** → Admin (`admin@ragpos.local`) đăng nhập và **duyệt** hộ kinh doanh đó → Chủ hộ đăng nhập, tạo nhân viên, sản phẩm và bắt đầu bán.

### Khởi động nhanh (những lần sau)

Mở Docker Desktop, mở cmd trong thư mục `RagPOS` (bước 2), rồi chạy **đúng lệnh ở bước 3** như lần đầu. Lần này script không build lại image, chỉ áp các migration database mới (nếu có) rồi bật service: mất khoảng **10–30 giây** và **dữ liệu cũ vẫn còn nguyên**.

Thêm tham số vào cuối lệnh để chọn chế độ khác (trên macOS/Linux/Git Bash dùng `bash scripts/start-local.sh` với `--full`, `--seed`, `--service web,order-service`):

| Lệnh | Khi nào dùng |
| --- | --- |
| `scripts\start-local.ps1` | Mặc định: bật lại từ image có sẵn. |
| `scripts\start-local.ps1 -Service web,order-service` | Vừa sửa mã của vài service: chỉ build lại các service đó rồi bật cả hệ thống. |
| `scripts\start-local.ps1 -Full` | Build lại mọi image, chờ healthy, kiểm database rồi nạp dữ liệu demo (dữ liệu cũ giữ nguyên; seed không tạo trùng). |
| `scripts\start-local.ps1 -Seed` | Chỉ nạp dữ liệu demo lên hệ thống đang chạy. |

Muốn tắt hệ thống (dữ liệu vẫn được giữ):

```bat
docker compose --env-file .env -f compose.local.yaml stop
```

### Khi gặp sự cố

| Hiện tượng | Cách xử lý |
| --- | --- |
| Báo lỗi không kết nối được Docker | Docker Desktop chưa mở hoặc chưa chạy xong. Mở lên, đợi *Engine running*, chạy lại lệnh. |
| Báo cổng đã bị dùng (*port is already allocated*) | Có chương trình khác đang dùng cổng 3000/8080/5433. Tắt chương trình đó, hoặc đổi số cổng (ví dụ `WEB_PORT=3001`) trong file `.env`. |
| Không đăng nhập được bằng mật khẩu Admin | Nếu máy đã từng chạy RagPOS trước đây, tài khoản Admin cũ vẫn giữ **mật khẩu cũ**; mật khẩu trong `.env` chỉ áp dụng khi tạo dữ liệu lần đầu. |
| Lỗi khác | Chạy lại lệnh ở bước 3. Nếu vẫn lỗi, gửi kết quả của lệnh `docker compose --env-file .env -f compose.local.yaml logs --tail=100` cho nhóm phát triển. |

> Đừng dùng lệnh `docker compose down -v`: lệnh này **xóa toàn bộ dữ liệu**.

File `.env` do script tạo ra chứa mật khẩu riêng của máy bạn: không gửi cho người khác, không đưa lên GitHub. Đặt `APP_ENV=test` trong file này nếu muốn trang chủ hiển thị bảng trạng thái các service thay cho màn hình đăng nhập.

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

Local chỉ mở các cổng trên loopback. Đổi cổng host bằng `.env`; cổng giữa các container không đổi. Xem [biến môi trường](docs/environment.md).

Web gọi API cùng origin qua `/api/*`; `web/proxy.ts` rewrite toàn bộ các nhóm đường dẫn cho phép (`/api/auth`, `products`, `categories`, `inventory`, `orders`, `returns`, `law`, `reports`, `customers`) tập trung qua `API_GATEWAY_URL` (`http://api-gateway:8080` trong Compose, mặc định `http://127.0.0.1:8080` khi dev ngoài Docker), nên mọi traffic từ trình duyệt đều đi qua lớp bảo vệ biên của API Gateway trong khi cookie phiên HttpOnly vẫn hoạt động cùng origin. Đường `/internal/**` giữa các service không đi qua Gateway.

## Cấu trúc repository

```text
RagPOS/
|-- web/                         Next.js: app/ (route), features/ (màn hình + gọi API), components/, lib/api.ts
|-- services/
|   |-- ragpos-common/           Thư viện chung: JWT + kiểm tra phiên từ xa, secret nội bộ, lỗi chuẩn, idempotency, outbox
|   |-- api-gateway/             Spring Cloud Gateway
|   |-- authentication-service/  Đăng ký, đăng nhập, PIN, khôi phục, hỗ trợ nhân viên, quản trị tenant (JPA)
|   |-- product-service/         Danh mục và sản phẩm
|   |-- customer-service/        Hồ sơ khách hàng
|   |-- inventory-service/       Tồn kho, phiếu kho, giữ hàng, kiểm kê theo phiên, nhận hàng trả
|   |-- order-service/           Đơn hàng, gắn khách, thu tiền mặt/QR, trả hàng (Sales)
|   |-- payment-service/         Thanh toán tiền mặt / QR giả lập (VietQR mock), hoàn tiền
|   |-- report-service/          Nhận sự kiện, đối soát, báo cáo doanh thu, xuất CSV
|   |-- rag-service/             Trợ lý hỏi đáp: số liệu bán hàng + tài liệu chủ hộ tải lên
|   `-- Dockerfile               Dockerfile chung (build context là gốc repo, ARG SERVICE_NAME)
|-- infra/postgres/              bootstrap.psql, sql/ (baseline 8 DB), migrations/<db>/, checks/
|-- scripts/start-local.*        Lệnh bắt đầu cho local
|-- compose.local.yaml           Bộ local: PostgreSQL + 9 service + web
|-- compose.yaml                 Bộ kết nối PostgreSQL bên ngoài (Neon)
|-- Dockerfile                   Image tập hợp artifact web/JAR
`-- docs/                        Quyết định, thiết kế database, hướng dẫn
```

## Database

Schema do `infra/postgres/bootstrap.psql` khởi tạo baseline (51 bảng: 44 nghiệp vụ + 7 hạ tầng `operation_requests`, `outbox_events`, `inbox_events`); migration thêm 11 bảng (product 5, inventory 4, knowledge 2), tổng **62 bảng `public`** trong 8 database, khớp `checks/verify.psql` (phân tích từng database ở [docs/database.md](docs/database.md)). Thay đổi sau baseline nằm trong `infra/postgres/migrations/<db>/`, được `initdb/10-ragpos.sh` áp dụng khi tạo volume mới; `scripts/start-local.*` chạy lại script này ở mọi chế độ khởi động (mỗi migration tự bỏ qua khi đã áp dụng), nên volume đã có cũng được cập nhật trước khi service khởi động. Database ngoài Compose: xem [migrations/README.md](infra/postgres/migrations/README.md). Mỗi service chỉ truy cập database của mình với role riêng. Xem [thiết kế database](docs/database.md).

## Lệnh local thường dùng

```bat
REM Kiểm tra cấu hình mà không in mật khẩu
docker compose --env-file .env -f compose.local.yaml config --quiet

REM Mở lại, giữ dữ liệu
docker compose --env-file .env -f compose.local.yaml up -d --wait

REM Xem trạng thái và log
docker compose --env-file .env -f compose.local.yaml ps
docker compose --env-file .env -f compose.local.yaml logs --tail=100 order-service payment-service

REM Kiểm tra lại SQL
docker compose --env-file .env -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/verify.psql
docker compose --env-file .env -f compose.local.yaml exec -T postgres psql -U postgres -d postgres -f /db/checks/smoke.psql

REM Dừng nhưng giữ Docker volume
docker compose --env-file .env -f compose.local.yaml stop
```

Đổi biến trong `.env` rồi `up -d --force-recreate <service>` để nạp cấu hình mới. Không dùng `down -v` như cách sửa lỗi: tùy chọn đó xóa dữ liệu local.

### Biến tùy chọn

| Biến | Ý nghĩa |
| --- | --- |
| `LLM_API_KEY`, `LLM_BASE_URL`, `LLM_CHAT_MODEL`, `LLM_CHAT_PATH`, `LLM_GATEWAY_ID` | Mô hình chat tương thích OpenAI cho trợ lý RagPOS (`rag-service`), mặc định `https://api.openai.com`, `gpt-4o-mini`, `/v1/chat/completions`. Dùng Cloudflare Workers AI qua AI Gateway: xem chú thích trong `.env.example`. Mô hình chỉ diễn đạt lại câu hỏi để tìm kiếm và viết câu trả lời dễ đọc; việc chọn dữ liệu (doanh thu, đơn hàng, tồn kho, tài liệu chủ hộ tải lên gồm cả văn bản pháp luật) do code quyết định, embedding chạy cục bộ trong Java. Bỏ trống khóa thì trợ lý trả lời bằng chính số liệu và đoạn tài liệu tìm được. Chi tiết: [services/rag-service/README.md](services/rag-service/README.md). |
| `INTERNAL_AUTH_SECRET` | Bí mật dùng chung giữa các service (header `X-Internal-Token`; auth nhận qua `X-Internal-Secret`). `PAYMENT_INTERNAL_TOKEN` (Bearer order → payment tiền mặt), `PAYMENT_WEBHOOK_SECRET` (HMAC webhook) và `JWT_SECRET` là các bí mật riêng. |

## Dữ liệu demo và kiểm thử end-to-end

`scripts/seed-demo.mjs` tạo dữ liệu demo qua gateway (idempotent): hộ "Tạp hóa Hoa Mai" đã duyệt, Chủ hộ + Quản lý + Thu ngân + Nhân viên kho (mật khẩu và PIN in ra cuối lệnh), 1 danh mục "Bánh kẹo", 10 sản phẩm có tồn đầu kỳ và ngưỡng cảnh báo, 4 khách hàng, 15 đơn tiền mặt đã hoàn tất do Thu ngân bán (vài đơn có giảm giá dòng hoặc giảm hóa đơn, hoàn tất vào ngày chạy seed; BK-009 và BK-010 xuống dưới ngưỡng tồn); không có chính sách giảm giá vì backend không có. `scripts/e2e-smoke.mjs` chạy luồng nghiệp vụ qua gateway trên một hộ mới mỗi lần (đăng ký/duyệt, nhân sự + PIN, sản phẩm, khách, phiếu nhập/xuất, đơn + giảm giá theo dòng, thanh toán tiền mặt, báo cáo, trả hàng, kiểm kê + điều chỉnh, hỏi đáp luật) và thoát 0 khi PASS. Cả hai cần Node 20+ và stack đang chạy (rag-service nếu muốn chạy bước luật, thiếu thì bước đó được bỏ qua); truyền `--base-url` và `--admin-password` hoặc đặt `BOOTSTRAP_ADMIN_PASSWORD` (hay `E2E_GATEWAY_URL` / `E2E_ADMIN_PASSWORD`).

Kiểm thử luồng nghiệp vụ qua Gateway bằng Python (chỉ thư viện chuẩn): `powershell -ExecutionPolicy Bypass -File scripts\e2e.ps1` (cần Git Bash và Python 3) dựng stack Compose cô lập (project `ragpos_e2e`, cổng 15433/18080/180xx), chạy `scripts/e2e_flow.py` (tiền mặt, trả hàng, báo cáo) rồi dọn; chạy `set E2E_KEEP=1` trước đó để giữ stack. Bản đồ bước và yêu cầu: [docs/traceability.md](docs/traceability.md). Stack e2e đặt `BOOTSTRAP_ADMIN_PASSWORD` riêng.

## Phát triển ngoài Docker

Backend cần JDK 21. Cài thư viện chung trước, rồi chạy service:

```bat
services\ragpos-common\mvnw.cmd -f services\ragpos-common\pom.xml install -DskipTests
services\order-service\mvnw.cmd -f services\order-service\pom.xml verify
```

Không có JDK 21 thì build/test trong container:

```bat
docker run --rm -v "%cd%\services:/w" -v ragpos-m2:/root/.m2 -w /w maven:3.9-eclipse-temurin-21-alpine sh -c "mvn -f ragpos-common/pom.xml -q install && mvn -f order-service/pom.xml verify"
```

Frontend:

```bat
docker compose --env-file .env -f compose.local.yaml stop web
cd web
npm ci
set APP_ENV=local
npm run dev
```

Khi chạy `npm run dev`, đặt các biến `*_SERVICE_URL` bằng `set` (hoặc dùng cổng mặc định `127.0.0.1:8081-8087` của proxy) cho `web/proxy.ts`; `API_BASE_URL` không còn được `web/proxy.ts` đọc. Kiểm tra bằng `npm run build` và `npm run lint`.

## Build riêng

```bat
REM Toàn bộ bộ local
docker compose --env-file .env -f compose.local.yaml build

REM Một service (context là gốc repo)
docker build -f services/Dockerfile --build-arg SERVICE_NAME=order-service -t ragpos-order-service .

REM Frontend
docker build -f web/Dockerfile -t ragpos-web web
```

## Kết nối PostgreSQL bên ngoài (Neon)

`compose.yaml` dùng database bên ngoài có sẵn extension pgvector. Sao chép `cloud.env.example` thành `.env.cloud` (Git bỏ qua; `.env` là file của stack local), điền JDBC URL/role cho tám database, chạy `bootstrap.psql` và các migration trước, rồi:

```bat
docker compose --env-file .env.cloud -f compose.yaml config --quiet
docker compose --env-file .env.cloud -f compose.yaml up --build -d --wait
```

## Tài liệu tiếp theo

- [Quyết định kỹ thuật và nghiệp vụ](docs/decisions.md)
- [Schema và giới hạn nghiệp vụ](docs/database.md)
- [Tích hợp vào bản clone, chạy Windows và sao lưu](docs/HUONG_DAN_TICH_HOP_CSDL.md)
- [Commit/push vào repository GitHub](docs/HUONG_DAN_PUSH_GITHUB.md)
- [Ma trận truy vết SRS → API → kiểm thử](docs/traceability.md)
- [Báo cáo kiểm thử](docs/BAO_CAO_KIEM_THU.md)
- [Quy ước code và kiến trúc](docs/conventions-and-architecture.md)
