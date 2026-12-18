# Handoff 01: Merge swagger vào nhánh và xử lý conflict

- **Trạng thái:** XONG (merge đang mở, đã stage, CHƯA commit, chờ PM duyệt)
- **Người thực hiện:** Claude (điều phối, Opus): task quan trọng, quyền cao nhất
- **Ngày:** 2026-12-16

## Bối cảnh
- Nhánh đích: `merge/conflict-pr11-pr15` (= `main` = `d999538`).
- Nguồn: `056e986` (`feat/backend-swagger-openapi`, 4 commit, merge-base `cbf4e94`).
- Lệnh: `git merge --no-ff --no-commit 056e986`.
- Stash `stash@{0}` ("temp", trên `test/merge-swagger-openapi-main`) KHÔNG bị động tới.

## Conflict và cách giải quyết (giữ cả hai phía, không đổi logic business)
| File | Cách giải quyết |
|---|---|
| `services/api-gateway/src/main/resources/application.yaml` | Giữ route `order-service` của main, thêm 5 route `*-api-docs` và block `springdoc` của swagger |
| `services/inventory-service/.../InventoryController.java` | Giữ mapping của main `{"/status", "/api/inventory/status"}`, thêm `@Operation` |
| `services/inventory-service/src/main/resources/application.yaml` | Giữ block `inventory:` của main, thêm block `springdoc:` (loại trừ `/internal/**`) |

## Auto-merge đã kiểm tra bằng mắt
- `compose.yaml`, `compose.local.yaml`: chỉ thêm env `*_SERVICE_URL` cho gateway và `SWAGGER_ENABLED` (cloud mặc định false, local mặc định true).
- `services/inventory-service/pom.xml`: chỉ thêm `springdoc-openapi-starter-webmvc-ui` 3.2.1.
- Endpoint internal của inventory là `/internal/inventory`, nằm trong exclude nên không lộ ra Swagger.

## Việc tiếp theo
- Task 02 (Codex): build và chạy test các module bị ảnh hưởng.
- Task 03 (Claude Sonnet): review bảo mật và độ phủ Swagger (product, payment).
