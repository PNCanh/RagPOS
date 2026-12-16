# Biến môi trường: local và cloud

Hai cấu hình chạy độc lập:

| Cách chạy | Compose | File môi trường |
| --- | --- | --- |
| Local có PostgreSQL/Neo4j trong Docker | `compose.local.yaml` | `.env.local-db` |
| Kết nối PostgreSQL/Neo4j bên ngoài | `compose.yaml` | `.env` |

Script `scripts/start-local.ps1` hoặc `scripts/start-local.sh` tạo mật khẩu local khi `.env.local-db` chưa có. Giữ cấu hình cloud trong `.env` riêng. Cả hai file chứa bí mật và được Git bỏ qua. `.env.example` là mẫu local; `cloud.env.example` là mẫu cloud, đều không chứa bí mật thật.

Dùng đầy đủ cờ để chọn cấu hình mong muốn:

```powershell
docker compose --env-file .env.local-db -f compose.local.yaml config --quiet
docker compose --env-file .env -f compose.yaml config --quiet
```

Chỉ chạy lệnh thứ hai sau khi đã cấu hình cloud. `config --quiet` kiểm tra mà không in toàn bộ giá trị mật khẩu.

## Local: mật khẩu và dữ liệu

| Biến | Công dụng |
| --- | --- |
| `POSTGRES_PASSWORD` | Mật khẩu quản trị PostgreSQL local, user `postgres` |
| `AUTH_DB_PASSWORD` | Role `ragpos_auth_app`, database `auth_db` |
| `PRODUCT_DB_PASSWORD` | Role `ragpos_product_app`, database `product_db` |
| `CUSTOMER_DB_PASSWORD` | Role `ragpos_customer_app`, database `customer_db` |
| `INVENTORY_DB_PASSWORD` | Role `ragpos_inventory_app`, database `inventory_db` |
| `SALES_DB_PASSWORD` | Role `ragpos_sales_app`, database `sales_db` |
| `PAYMENT_DB_PASSWORD` | Role `ragpos_payment_app`, database `payment_db` |
| `REPORT_DB_PASSWORD` | Role `ragpos_report_app`, database `reporting_db` |
| `KNOWLEDGE_DB_PASSWORD` | Role `ragpos_knowledge_app`, database `knowledge_db` |
| `NEO4J_PASSWORD` | Mật khẩu Neo4j local, username `neo4j` |
| `JWT_SECRET` | Bí mật JWT dành cho phần Auth sẽ triển khai; không đồng nghĩa đã có API đăng nhập |

Các mật khẩu role PostgreSQL nhập thủ công phải có ít nhất 20 ký tự; script tự sinh 64 ký tự hex. Dùng mật khẩu Neo4j riêng dài ít nhất 8 ký tự.

Khởi tạo PostgreSQL local dùng các giá trị này để đặt mật khẩu role. Thay file sau khi volume đã có dữ liệu không tự đổi mật khẩu trong PostgreSQL hoặc Neo4j; cần đổi trong hệ quản trị tương ứng và cập nhật cấu hình cùng lúc.

## Cổng host local

| Biến | Mặc định |
| --- | ---: |
| `WEB_PORT` | 3000 |
| `GATEWAY_PORT` | 8080 |
| `AUTH_PORT` | 8081 |
| `INVENTORY_PORT` | 8082 |
| `ORDER_PORT` | 8083 |
| `RAG_PORT` | 8084 |
| `REPORT_PORT` | 8085 |
| `POSTGRES_PORT` | 5433 |
| `NEO4J_HTTP_PORT` | 7474 |
| `NEO4J_BOLT_PORT` | 7687 |

Đây là cổng trên máy cá nhân. Service trong Docker vẫn gọi nhau bằng tên service và cổng container. Nếu đổi Gateway host, đổi `NEXT_PUBLIC_API_BASE_URL` theo địa chỉ browser mới. Không cần đổi URL nội bộ web → Gateway.

## Cloud: datasource theo service

Các JDBC URL cần chỉ rõ database của service; giữ password ở biến riêng, không đưa vào URL.

| Backend | URL bắt buộc | Username, mặc định | Password bắt buộc |
| --- | --- | --- | --- |
| Auth | `AUTH_DATABASE_URL` | `AUTH_DATABASE_USERNAME`, `ragpos_auth_app` | `AUTH_DATABASE_PASSWORD` |
| Inventory | `INVENTORY_DATABASE_URL` | `INVENTORY_DATABASE_USERNAME`, `ragpos_inventory_app` | `INVENTORY_DATABASE_PASSWORD` |
| Order/Sales | `SALES_DATABASE_URL` | `SALES_DATABASE_USERNAME`, `ragpos_sales_app` | `SALES_DATABASE_PASSWORD` |
| Report | `REPORT_DATABASE_URL` | `REPORT_DATABASE_USERNAME`, `ragpos_report_app` | `REPORT_DATABASE_PASSWORD` |
| RAG SQL | `KNOWLEDGE_DATABASE_URL` | `KNOWLEDGE_DATABASE_USERNAME`, `ragpos_knowledge_app` | `KNOWLEDGE_DATABASE_PASSWORD` |

Ví dụ hình thức URL, thay host và database bằng thông tin đã được chuẩn bị:

```dotenv
AUTH_DATABASE_URL=jdbc:postgresql://YOUR_UNPOOLED_HOST/auth_db?sslmode=require
AUTH_DATABASE_USERNAME=ragpos_auth_app
AUTH_DATABASE_PASSWORD=DIEN_MAT_KHAU_RIENG
```

Một biến cũ `DATABASE_HOST` không tự tạo tám database hoặc tách tài khoản. Không trỏ tất cả URL về `neondb` dùng chung để bỏ qua lỗi. Xem [database.md](database.md) trước khi khởi tạo cloud hoặc chuyển dữ liệu từ mô hình cũ.

## Neo4j cloud

| Biến | Công dụng |
| --- | --- |
| `NEO4J_URI` | URI Bolt của nhà cung cấp, ví dụ `neo4j+s://...` |
| `NEO4J_USERNAME` | Username Neo4j |
| `NEO4J_PASSWORD` | Password Neo4j |
| `NEO4J_DATABASE` | Database Neo4j, mặc định `neo4j` |

Job `neo4j-init` dùng những giá trị này để áp dụng `infra/neo4j/init.cypher`. Bộ local dùng Neo4j riêng trong Docker; không tự kết nối Neo4j cloud đang có của bạn.

## Frontend và các chế độ giao diện

| Biến | Công dụng |
| --- | --- |
| `APP_ENV=test` | Dashboard kiểm tra readiness sáu backend; mặc định bộ local |
| `APP_ENV=local` | Giao diện demo hiện có; mặc định bộ cloud được giữ từ dự án gốc |
| `NEXT_PUBLIC_API_BASE_URL` | Địa chỉ Gateway nhìn từ browser, mặc định `http://localhost:8080` |
| `API_BASE_URL`, `API_GATEWAY_URL` và các `*_SERVICE_URL` | URL nội bộ cho Next.js chạy trong container; Compose đặt theo tên service |

`APP_ENV=local` chưa làm UI dùng PostgreSQL: UI vẫn lưu dữ liệu demo trong bộ nhớ. Khi đổi biến của container, chạy `up -d --force-recreate web` với đúng file môi trường và Compose; `restart` không nạp lại file môi trường.

Next.js chạy trực tiếp bằng `npm run dev` từ `web` đọc `web/.env.local`, không tự đọc `.env` hoặc `.env.local-db` ở root. Nếu backend port khác mặc định, đặt URL tương ứng để dashboard dev kiểm tra đúng nơi.

## Payment tiền mặt

Mặc định profile `payments` tắt và `PAYMENT_SERVICE_URL=false`. Khi bật, đặt `PAYMENT_SERVICE_URL=http://payment-service:8088` và cùng một `PAYMENT_INTERNAL_TOKEN` ngẫu nhiên cho Order và Payment. Dùng ít nhất 32 ký tự gồm chữ cái ASCII, số, gạch ngang hoặc gạch dưới. Payment dừng khởi động nếu token thiếu hoặc sai định dạng. Không lưu giá trị thật vào Git.

- Local dùng `PAYMENT_DB_PASSWORD` và database payment_db đã bootstrap. Xem [hướng dẫn chạy](sales-payment/PAYMENT_MVP.md).
- DB ngoài dùng `PAYMENT_DATABASE_URL` (JDBC tới payment_db), `PAYMENT_DATABASE_USERNAME` và `PAYMENT_DATABASE_PASSWORD`. Dùng file `.env` riêng dựa trên `cloud.env.example`. Kiểm tra cấu hình bằng `docker compose --env-file .env -f compose.yaml --profile payments config --quiet`, sau đó chạy `docker compose --env-file .env -f compose.yaml --profile payments up -d --build payment-service order-service`.
- Cổng 8088 chỉ dùng trong mạng Compose. Readiness xác nhận ứng dụng và DB, thu mới vẫn cần Inventory. Tra cứu kết quả đã ghi và đóng đơn chưa thu có thể hoạt động độc lập.

## Biến tích hợp thanh toán chưa dùng

Dự án gốc có định hướng `VNPAY_TMN_CODE`, `VNPAY_HASH_SECRET`, `VNPAY_URL`, `VNPAY_RETURN_URL`, `VNPAY_IPN_URL`. Bản tích hợp database không triển khai thanh toán VNPay và không cần các giá trị này để chạy bộ local. Khi triển khai thanh toán thật, thêm cấu hình và xác minh callback trong service sở hữu Payment.

## Giữ cấu hình riêng

Không commit `.env`, `.env.local-db`, `.env.local`, password, token, key hoặc dump dữ liệu. Xem `git diff --cached --name-only` trước khi commit. Khi bí mật đã bị push, đổi bí mật đó; `.gitignore` không tự xóa lịch sử.
