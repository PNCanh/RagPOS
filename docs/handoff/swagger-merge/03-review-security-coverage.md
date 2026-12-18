# Handoff 03: Review bảo mật và độ phủ Swagger sau merge

- **Trạng thái:** XONG
- **Người thực hiện:** Claude Sonnet (subagent review, chỉ đọc). Claude Opus đã kiểm chứng lại các điểm chính.
- **Ngày:** 2026-12-16

## CRITICAL
Không có.
- Main không sửa `authentication-service` sau `cbf4e94` (diff rỗng, đã kiểm chứng), nên `SecurityConfig` của swagger áp vào sạch. Docs chỉ được `permitAll` khi `springdoc.api-docs.enabled=true`, và `anyRequest().authenticated()` vẫn giữ nguyên.
- `paths-to-exclude: /internal/**` có ở auth, inventory, order, rag, report (đã kiểm chứng). Pattern này phủ `InternalInventoryController` (`/internal/inventory`) mà main mới thêm.
- `compose.yaml` (cloud) đặt `SWAGGER_ENABLED` mặc định false. `compose.local.yaml` đặt mặc định true.

## OUT-OF-SCOPE (cần PM quyết định)
1. **Chưa có Swagger cho `product-service` và `payment-service`.** Hai service này có trên main nhưng nhánh swagger chưa biết tới. Nếu thêm thì cần: pom, `OpenApiConfig`, yaml, compose, route gateway `/api-docs/...` và urls, cập nhật `GatewayOpenApiTests` (đang assert 5 URL) và docs. Ngoài ra phải xử lý cổng 8086, đang bị payment và `PRODUCT_SERVICE_URL` dùng trùng.
2. **Gateway chưa có route API cho product và payment.** Đây là vấn đề sẵn có trên main.
3. **Thiếu mô tả cho các controller inventory mới.** Controller mới trên main chưa có `@Tag`/`@Operation`. Springdoc vẫn tự sinh docs nhưng không có mô tả.
4. **Có thể sai route inventory qua gateway (vấn đề sẵn có trên main).** Gateway dùng `StripPrefix=2` trong khi controller map `/api/inventory/...`, nên request đi qua gateway có thể 404. Merge không gây ra lỗi này.

## MINOR (không sửa, để giữ nguyên thiết kế của nhánh swagger)
- **Docs bật mặc định ngoài compose.** Trong yaml các service, `SWAGGER_ENABLED` mặc định là `true`, nên deploy không qua compose sẽ bật docs. Inventory, order, rag, report không có Spring Security.
- **Route docs của gateway luôn bật.** Các route `/api-docs/*` không phụ thuộc vào `SWAGGER_ENABLED`.
- **Default URL order không khớp nhau.** Route docs order mặc định `localhost:8083`, route API mặc định `order-service:8083`. Compose đã set biến, nên không ảnh hưởng.
