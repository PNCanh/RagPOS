# Handoff 05: Swagger cho product-service và payment-service, payment chuyển sang 8088

- **Trạng thái:** XONG, commit `4fd326b` (local)
- **Người thực hiện:** Codex (`gpt-6.2-astra`, effort medium). Claude Opus đã review diff rồi mới commit.
- **Ngày:** 2026-12-16

## Thay đổi
- **product-service, payment-service:** thêm springdoc 3.2.1, `configuration/OpenApiConfig.java`, block `springdoc` (loại trừ `/internal/**`) và `*OpenApiTests`.
- **Gateway:** thêm route `/api-docs/product-service` (8086) và `/api-docs/payment-service` (8088), thêm 2 mục vào Swagger UI. `GatewayOpenApiTests` giờ kiểm tra 7 URL.
- **Cổng payment 8086 → 8088:** sửa trong yaml, Dockerfile, healthcheck của compose, `.env.example`, `cloud.env.example`, `docs/environment.md`, `docs/sales-payment/*`.
- **`SWAGGER_ENABLED`:** giữ nguyên mặc định (yaml của service là true, compose.yaml là false, compose.local.yaml là true).

## Test
| Module | Pass | Fail | Skip |
|---|---|---|---|
| api-gateway | 4 | 0 | 0 |
| product-service | 50 | 0 | 11 (thiếu `PRODUCT_TEST_JDBC_URL`) |
| payment-service | 2 | 0 | 8 (thiếu `PAYMENT_TEST_JDBC_URL`) |
| order-service | 13 | 0 | 28 (thiếu `SALES_TEST_JDBC_URL`) |

## Còn tồn đọng (xử lý trong phần nối service, T06 trở đi)
- Compose (cả cloud và local) chưa có `product-service`. Gateway đã có env `PRODUCT_SERVICE_URL=http://product-service:8086`, nhưng route docs sẽ lỗi kết nối cho tới khi product được thêm vào compose.
- Payment vẫn nằm sau profile `payments` của compose.
