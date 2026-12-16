# Biến môi trường: local và cloud

Hai cấu hình chạy độc lập:

| Cách chạy | Compose | File môi trường |
| --- | --- | --- |
| Local có PostgreSQL (pgvector) trong Docker | `compose.local.yaml` | `.env.local-db` |
| Kết nối PostgreSQL bên ngoài (Neon) | `compose.yaml` | `.env` |

Script `scripts/start-local.ps1` hoặc `scripts/start-local.sh` tạo mật khẩu local khi `.env.local-db` chưa có. Giữ cấu hình cloud trong `.env` riêng. Cả hai file chứa bí mật và được Git bỏ qua. `.env.example` là mẫu local; `cloud.env.example` là mẫu cloud, đều không chứa bí mật thật.

```powershell
docker compose --env-file .env.local-db -f compose.local.yaml config --quiet
docker compose --env-file .env -f compose.yaml config --quiet
```

`config --quiet` kiểm tra mà không in giá trị mật khẩu.

## Local: mật khẩu và bí mật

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
| `JWT_SECRET` | Bí mật HS256 ký access token; mọi service dùng chung để xác minh (tối thiểu 32 byte) |
| `INTERNAL_AUTH_SECRET` | Bí mật cho gọi giữa service qua header `X-Internal-Token` |
| `BOOTSTRAP_ADMIN_PASSWORD` | Mật khẩu tài khoản Admin hệ thống `admin@ragpos.local` được seed lần đầu |

Mật khẩu role PostgreSQL nhập thủ công phải có ít nhất 20 ký tự; script tự sinh 64 ký tự hex. Thay file sau khi volume đã có dữ liệu không tự đổi mật khẩu trong PostgreSQL; cần đổi trong hệ quản trị rồi cập nhật cấu hình cùng lúc.

## Tùy chọn nghiệp vụ

| Biến | Công dụng |
| --- | --- |
| `LLM_API_KEY` | Khóa API tương thích OpenAI cho trợ lý luật. Bỏ trống: chỉ tìm kiếm toàn văn và trả lời mẫu ghép từ điều khoản tìm được |
| `LLM_BASE_URL` | Mặc định `https://api.openai.com`; đổi sang endpoint OpenAI-compatible khác (ví dụ Gemini) |
| `LLM_CHAT_MODEL`, `LLM_EMBEDDING_MODEL` | Tên model chat và embedding |
| `LLM_EMBEDDINGS_PATH`, `LLM_CHAT_PATH` | Đường dẫn endpoint dưới `LLM_BASE_URL`; mặc định `/v1/embeddings` và `/v1/chat/completions` (Gemini: `/embeddings`, `/chat/completions`) |
| `PAYMENT_MOCK_ENABLED` | `true` bật nhà cung cấp QR giả lập và endpoint giả lập khách đã thanh toán; đặt `false` khi tích hợp cổng thật |
| `JWT_ISSUER` | Issuer của access token, mặc định `ragpos-auth`; Compose đặt sẵn |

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
| `PRODUCT_PORT` | 8086 |
| `CUSTOMER_PORT` | 8087 |
| `PAYMENT_PORT` | 8088 |
| `POSTGRES_PORT` | 5433 |

Đây là cổng trên máy cá nhân. Service trong Docker gọi nhau bằng tên service và cổng container; web gọi API cùng origin qua `/api/*` nên không cần biến địa chỉ Gateway cho browser.

## Cloud: datasource theo service

Các JDBC URL cần chỉ rõ database của service; giữ password ở biến riêng, không đưa vào URL.

| Backend | URL bắt buộc | Username, mặc định | Password bắt buộc |
| --- | --- | --- | --- |
| Auth | `AUTH_DATABASE_URL` | `AUTH_DATABASE_USERNAME`, `ragpos_auth_app` | `AUTH_DATABASE_PASSWORD` |
| Product | `PRODUCT_DATABASE_URL` | `PRODUCT_DATABASE_USERNAME`, `ragpos_product_app` | `PRODUCT_DATABASE_PASSWORD` |
| Customer | `CUSTOMER_DATABASE_URL` | `CUSTOMER_DATABASE_USERNAME`, `ragpos_customer_app` | `CUSTOMER_DATABASE_PASSWORD` |
| Inventory | `INVENTORY_DATABASE_URL` | `INVENTORY_DATABASE_USERNAME`, `ragpos_inventory_app` | `INVENTORY_DATABASE_PASSWORD` |
| Order/Sales | `SALES_DATABASE_URL` | `SALES_DATABASE_USERNAME`, `ragpos_sales_app` | `SALES_DATABASE_PASSWORD` |
| Payment | `PAYMENT_DATABASE_URL` | `PAYMENT_DATABASE_USERNAME`, `ragpos_payment_app` | `PAYMENT_DATABASE_PASSWORD` |
| Report | `REPORT_DATABASE_URL` | `REPORT_DATABASE_USERNAME`, `ragpos_report_app` | `REPORT_DATABASE_PASSWORD` |
| RAG | `KNOWLEDGE_DATABASE_URL` | `KNOWLEDGE_DATABASE_USERNAME`, `ragpos_knowledge_app` | `KNOWLEDGE_DATABASE_PASSWORD` |

```dotenv
AUTH_DATABASE_URL=jdbc:postgresql://YOUR_UNPOOLED_HOST/auth_db?sslmode=require
AUTH_DATABASE_USERNAME=ragpos_auth_app
AUTH_DATABASE_PASSWORD=DIEN_MAT_KHAU_RIENG
```

Database cloud phải có extension `vector` và `unaccent` (Neon hỗ trợ sẵn). Không trỏ tất cả URL về một database dùng chung. Xem [database.md](database.md) trước khi khởi tạo cloud.

## Frontend

| Biến | Công dụng |
| --- | --- |
| `APP_ENV=local` | Màn hình đăng nhập (mặc định khi dùng script start-local) |
| `APP_ENV=test` | Trang chủ hiển thị readiness của chín backend |
| `AUTH_SERVICE_URL`, `PRODUCT_SERVICE_URL`, `INVENTORY_SERVICE_URL`, `ORDER_SERVICE_URL`, `RAG_SERVICE_URL`, `REPORT_SERVICE_URL`, `CUSTOMER_SERVICE_URL` | Đích `web/proxy.ts` rewrite `/api/*` tới (mặc định `http://127.0.0.1:8081/8086/8082/8083/8084/8085/8087`). Compose hiện đặt `AUTHENTICATION_SERVICE_URL` (không phải `AUTH_SERVICE_URL`) và chưa đặt `PRODUCT_SERVICE_URL`, `CUSTOMER_SERVICE_URL` cho web |
| `API_GATEWAY_URL` và các `*_SERVICE_URL` | URL nội bộ cho trang trạng thái readiness |

Job `neo4j-init` dùng những giá trị này để áp dụng `infra/neo4j/init.cypher`. Bộ local dùng Neo4j riêng trong Docker; không tự kết nối Neo4j cloud đang có của bạn.

## Frontend và các chế độ giao diện

| Biến | Công dụng |
| --- | --- |
| `APP_ENV=test` | Dashboard kiểm tra readiness sáu backend; mặc định bộ local |
| `APP_ENV=local` | Giao diện demo hiện có; mặc định bộ cloud được giữ từ dự án gốc |
| `NEXT_PUBLIC_API_BASE_URL` | Địa chỉ Gateway nhìn từ browser, mặc định `http://localhost:8080` |
| `API_BASE_URL`, `API_GATEWAY_URL`, `*_SERVICE_URL` | URL nội bộ cho Next.js trong container; `web/proxy.ts` chỉ đọc các `*_SERVICE_URL` nêu trên, `API_BASE_URL` không còn được web đọc |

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
