# Tài liệu API chuẩn Swagger / OpenAPI 3 cho RagPOS

Toàn bộ các Backend microservices sử dụng Spring Boot 4.1.1 đều đã tích hợp **Springdoc OpenAPI 3 (`3.2.1`)** và được tổng hợp tập trung tại **API Gateway** để Frontend và QA có thể tra cứu schema, request/response DTO và thử nghiệm trực tiếp ("Try it out").

---

## 1. Địa chỉ truy cập Swagger UI & OpenAPI Spec

### Cổng tập trung qua API Gateway (Khuyến nghị cho Frontend)

- **Swagger UI tổng hợp:** `http://localhost:8080/swagger-ui.html`
- Chọn từng microservice ở dropdown **Select a definition** ở góc trên bên phải:

| Service | OpenAPI JSON (qua Gateway) | Mục đích |
|---|---|---|
| **Authentication Service** | `http://localhost:8080/api-docs/authentication-service` | Đăng ký, đăng nhập mật khẩu/Quick PIN, OTP khôi phục mật khẩu, nhân sự, phân quyền `ALLOW`/`DENY`, quản trị `SYSTEM_ADMIN` |
| **Product Service** | `http://localhost:8080/api-docs/product-service` | Danh mục sản phẩm, SKU, đơn vị tính, khởi tạo tồn kho ban đầu |
| **Inventory Service** | `http://localhost:8080/api-docs/inventory-service` | Tồn kho, kiểm kê, điều chỉnh tồn kho, phiếu nhập/xuất, cảnh báo, giữ hàng |
| **Order Service** | `http://localhost:8080/api-docs/order-service` | Đơn hàng bán lẻ (POS), giỏ hàng nháp, lịch sử đơn |
| **RAG Service (Spring Boot)** | `http://localhost:8080/api-docs/rag-service` | Tra cứu văn bản pháp luật hộ kinh doanh & hỏi đáp Graph-RAG |
| **Customer Service** | `http://localhost:8080/api-docs/customer-service` | Hồ sơ khách hàng, tìm kiếm theo số điện thoại và thông tin liên hệ |
| **Payment Service** | `http://localhost:8080/api-docs/payment-service` | Tra cứu thanh toán `/api/payments/**`, mock xác nhận/thất bại và webhook thanh toán |
| **Report Service** | `http://localhost:8080/api-docs/report-service` | Báo cáo doanh thu, sổ quỹ, tồn kho và thuế |

### Truy cập trực tiếp từng Service (Khi dev chỉ bật 1 service cục bộ)

| Service | Swagger UI | OpenAPI JSON | OpenAPI YAML |
|---|---|---|---|
| `authentication-service` | `http://localhost:8081/swagger-ui.html` | `http://localhost:8081/v3/api-docs` | `http://localhost:8081/v3/api-docs.yaml` |
| `product-service` | `http://localhost:8086/swagger-ui.html` | `http://localhost:8086/v3/api-docs` | `http://localhost:8086/v3/api-docs.yaml` |
| `inventory-service` | `http://localhost:8082/swagger-ui.html` | `http://localhost:8082/v3/api-docs` | `http://localhost:8082/v3/api-docs.yaml` |
| `order-service` | `http://localhost:8083/swagger-ui.html` | `http://localhost:8083/v3/api-docs` | `http://localhost:8083/v3/api-docs.yaml` |
| `rag-service` (Spring Boot) | `http://localhost:8084/swagger-ui.html` | `http://localhost:8084/v3/api-docs` | `http://localhost:8084/v3/api-docs.yaml` |
| `customer-service` | `http://localhost:8087/swagger-ui.html` | `http://localhost:8087/v3/api-docs` | `http://localhost:8087/v3/api-docs.yaml` |
| `payment-service` | `http://localhost:8088/swagger-ui.html` | `http://localhost:8088/v3/api-docs` | `http://localhost:8088/v3/api-docs.yaml` |
| `report-service` | `http://localhost:8085/swagger-ui.html` | `http://localhost:8085/v3/api-docs` | `http://localhost:8085/v3/api-docs.yaml` |

> **Lưu ý về Python FastAPI trong `services/rag-service`:** Nếu chạy module Python độc lập (`services/rag-service/src/main/api.py`), FastAPI tự cung cấp Swagger UI tại `/docs` và spec tại `/openapi.json`.
>
> **Lưu ý về `payment-service`:** Các endpoint công khai `/api/payments/**` đã được đưa lên Swagger UI qua Gateway (`/api-docs/payment-service`); các endpoint nội bộ `/internal/payments/**` vẫn được loại khỏi OpenAPI.

---

## 2. Cách xác thực khi dùng Swagger UI ("Try it out")

Hệ thống hỗ trợ 2 cơ chế xác thực song song (tương ứng `cookieAuth` và `bearerAuth` trong OpenAPI):

1. **HttpOnly Cookie (`ragpos_access_token` — mặc định cho trình duyệt Web):**
   - Mở `http://localhost:8080/swagger-ui.html` (chọn **Authentication Service**).
   - Gọi endpoint `POST /api/auth/login` (hoặc `POST /api/auth/login/pin`).
   - Trình duyệt tự động lưu cặp HttpOnly cookie `ragpos_access_token` và `ragpos_refresh_token` cho cùng origin `http://localhost:8080`.
   - Mọi request gọi tiếp theo (như `GET /api/auth/me`, `GET /api/auth/staff`, `GET /api/auth/admin/tenants`) sẽ tự động đính kèm cookie.
2. **Bearer JWT (`Authorization: Bearer <token>` — tùy chọn cho Postman/CLI):**
   - Bấm nút **Authorize** trên Swagger UI, chọn **`bearerAuth`** và dán access token JWT.

> Các endpoint công khai không cần đăng nhập gồm: `POST /api/auth/register`, `POST /api/auth/login`, `POST /api/auth/refresh`, `POST /api/auth/password/forgot`, `POST /api/auth/password/reset`.

---

## 3. Chuẩn lỗi phản hồi (`ApiErrorResponse`)

Các API xác thực và quản trị trả lỗi JSON thống nhất theo cấu trúc:

```json
{
  "timestamp": "2026-12-10T13:00:00Z",
  "status": 400,
  "code": "VALIDATION_FAILED",
  "message": "Dữ liệu đầu vào không hợp lệ.",
  "fieldErrors": {
    "email": "Email không đúng định dạng."
  }
}
```

> Lưu ý: Tên trường mã lỗi trong `authentication-service` là **`code`** (không phải `errorCode`).

---

## 4. Tích hợp với Frontend & Công cụ ngoài (Postman / Bruno / TypeScript)

- **Import vào Postman / Bruno / Insomnia:**
  - Chọn *Import -> Link* và dán `http://localhost:8080/api-docs/<service>` (ví dụ `http://localhost:8080/api-docs/authentication-service`).
- **Sinh TypeScript types tự động cho Next.js (`web/`):**
  ```bash
  npx openapi-typescript http://localhost:8080/api-docs/authentication-service -o types/auth-api.d.ts
  ```
- Lưu ý cấu hình `fetch(..., { credentials: "include" })` ở Frontend khi gọi qua `api-gateway` để trình duyệt gửi kèm HttpOnly cookies.

---

## 5. Bật / Tắt Swagger theo môi trường (`SWAGGER_ENABLED`)

- Biến môi trường `SWAGGER_ENABLED` điều khiển cả `/v3/api-docs` và `/swagger-ui.html` trên toàn bộ 8 Spring Boot services:
  - `compose.local.yaml`: mặc định **`true`** phục vụ phát triển cục bộ.
  - `compose.yaml` (production/cloud): mặc định **`false`** để tắt hoàn toàn Swagger UI và chặn `/v3/api-docs/**` tại `SecurityConfig`.
- Toàn bộ endpoint nội bộ `/internal/**` được loại bỏ khỏi OpenAPI bằng cả `springdoc.paths-to-exclude: /internal/**` và `@Hidden` (chỉ giao tiếp nội bộ giữa các service với `X-Internal-Secret`, không bao giờ public qua `api-gateway`).

---

## 6. Quy ước cho Backend Developer khi thêm API mới

1. Gắn `@Tag(name = "...", description = "...")` ở cấp `@RestController` và `@Operation(summary = "...")` cho mỗi handler method.
2. Nếu endpoint là **public** (không cần cookie/Bearer), gắn `@SecurityRequirements` (annotation rỗng) để Swagger UI không hiển thị ổ khóa.
3. Nếu tạo controller `/internal/**` phục vụ giao tiếp nội bộ, luôn gắn `@Hidden` lên class (ngoài cấu hình `paths-to-exclude: /internal/**` đã có sẵn).
4. Không lưu file JSON/YAML sinh tay vào Git trừ khi có yêu cầu cụ thể — OpenAPI spec được sinh trực tiếp từ code và DTO để luôn khớp 100% với implementation.
