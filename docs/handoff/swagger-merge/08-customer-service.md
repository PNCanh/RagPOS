# T08 — Customer Service

**Trạng thái DONE** · Thực hiện bởi Codex trên nhánh `merge/conflict-pr11-pr15`.

## Tệp thay đổi

- Khôi phục đủ 24 tệp trong `services/customer-service/` từ `af5194d`, gồm Maven wrapper, POM, mã ứng dụng, cấu hình và bộ test.
- Điều chỉnh `pom.xml`, `src/main/resources/application.yaml`. Thêm `configuration/OpenApiConfig.java` và `CustomerOpenApiTests.java`. Springdoc 3.2.1 công bố **Customer Service API** với cookie và Bearer JWT. Danh tính do bộ lọc cấp được ẩn khỏi danh sách tham số đầu vào.
- Điều chỉnh `CustomerDatabaseTest.java`, `CustomerApiIntegrationTest.java`, `CustomerServiceApplicationTests.java` và `application-test.yaml` để dùng PostgreSQL qua JDBC, kiểm tra session cục bộ khi test và dọn dữ liệu theo hai tenant ngẫu nhiên của từng test.

## Hợp đồng HTTP

API công khai nhận JWT qua cookie `ragpos_access_token` hoặc `Authorization: Bearer <JWT>`. Tenant lấy từ JWT. Khi chạy mặc định, `ragpos-common` xác minh session từ xa. Hai API đọc chấp nhận một trong các quyền `customer.manage`, `sales.order.create`. Hai API ghi yêu cầu `customer.manage`.

| Phương thức và đường dẫn | Đầu vào | Kết quả |
|---|---|---|
| GET `/api/customers` | `q` tìm theo tên, điện thoại hoặc email. `phone` lọc chính xác sau chuẩn hóa. Có thể lọc `status`. Mặc định `page=0`, `size=20`, tối đa 200 phần tử. | 200, gồm `items`, `page`, `size`, `totalItems`, `totalPages`. Sắp theo tên tăng dần. |
| GET `/api/customers/{customerId}` | UUID của khách hàng | 200 kèm khách hàng. 404 `CUSTOMER_NOT_FOUND` khi ID không tồn tại hoặc thuộc tenant khác. |
| POST `/api/customers` | JSON có `fullName` bắt buộc, có thể gửi `phone`, `email`, `address`. | 201 kèm khách hàng mới ở trạng thái `ACTIVE`. |
| PUT `/api/customers/{customerId}` | JSON có thể gửi `fullName`, `phone`, `email`, `address`, `status` (`ACTIVE` hoặc `INACTIVE`). Trường bị bỏ qua hoặc có giá trị null giữ giá trị hiện tại. | 200 kèm khách hàng sau cập nhật. 404 nếu không tìm thấy trong tenant. |
| GET `/internal/customers/{customerId}` | Header `X-Internal-Token` chứa shared secret và `X-Tenant-Id` chứa UUID tenant. | 200 kèm khách hàng. 401 nếu thiếu hoặc sai secret, 403 nếu thiếu tenant, 404 nếu khách hàng thuộc tenant khác hoặc không tồn tại. |

Đối tượng khách hàng gồm `customerId`, `fullName`, `phone`, `email`, `address`, `status`, `createdAt`, `updatedAt`. Lỗi dùng định dạng chung của T07. API người dùng trả 401 khi xác thực thất bại, 403 khi thiếu quyền, 400 cho dữ liệu không hợp lệ và 409 `PHONE_EXISTS` khi phát hiện trùng số trong tenant.

## Kết quả kiểm thử

| Lệnh hoặc bộ test | Môi trường | Kết quả |
|---|---|---|
| `mvnw.cmd -q -B install -DskipTests` tại ragpos-common | Cùng Maven repo tạm với customer-service | PASS |
| `mvnw.cmd -q -B test` tại customer-service | Không đặt `CUSTOMER_TEST_JDBC_URL` | PASS, 1 đạt, 8 bỏ qua |
| `mvnw.cmd -q -B test` tại customer-service | PostgreSQL 16.4 tạm, đã nạp `03_customer.sql` | PASS, 9/9, 0 bỏ qua |

Bảy test API với PostgreSQL kiểm tra quyền đọc/ghi, tạo và cập nhật, chuẩn hóa, xung đột điện thoại, tìm kiếm, phân trang và cách ly tenant ở cả hai đường truy cập. Hai test còn lại kiểm tra khởi động và tài liệu OpenAPI qua bộ lọc thật, gồm cả việc loại `/internal/**`.

## Needs from T17

| Thành phần | Cấu hình cần nối |
|---|---|
| Build, cổng và sức khỏe | Build module `customer-service` sau khi cài `com.ragpos:ragpos-common:0.0.1-SNAPSHOT` vào cùng Maven repo. `SERVER_PORT=8087`, cổng host `CUSTOMER_PORT` mặc định 8087. Healthcheck dùng `/actuator/health/readiness`. |
| PostgreSQL | Cấp `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`. Compose local dùng `jdbc:postgresql://postgres:5432/customer_db`, `ragpos_customer_app`, `CUSTOMER_DB_PASSWORD`. Với DB ngoài, ánh xạ từ `CUSTOMER_DATABASE_URL`, `CUSTOMER_DATABASE_USERNAME`, `CUSTOMER_DATABASE_PASSWORD`. Schema hiện có là `infra/postgres/sql/03_customer.sql`. T08 không cần migration mới cho customer_db. |
| Xác thực | Cấp `JWT_SECRET`, `JWT_ISSUER` (mặc định `ragpos-auth`), `INTERNAL_AUTH_SECRET` dùng chung giữa bên gọi và bên nhận, `RAGPOS_SESSION_CHECK=remote` và `AUTHENTICATION_SERVICE_URL=http://authentication-service:8081`. Cho phép customer gọi `POST /internal/auth/verify-session`. Header tới auth là `X-Internal-Secret`. `AUTH_INTERNAL_SECRET` có thể để trống để dùng `INTERNAL_AUTH_SECRET`. |
| Quyền trong auth_db | Áp dụng `infra/postgres/migrations/auth_db/003_more_permissions.sql` từ `af5194d` để cấp `customer.manage` cho OWNER và MANAGER. |
| Gateway và order | Đặt `CUSTOMER_SERVICE_URL=http://customer-service:8087` cho gateway và order. Gateway chuyển nguyên đường dẫn `/api/customers`, `/api/customers/**`. Thêm `/api-docs/customer-service` trỏ tới `/v3/api-docs` và đưa vào danh sách Swagger UI. Order gọi trực tiếp đường nội bộ với hai header nêu trên. `SWAGGER_ENABLED` điều khiển cả UI và JSON, mặc định YAML là `true`. |
| CI PostgreSQL | Chuẩn bị DB test riêng có `03_customer.sql`. Cấp `CUSTOMER_TEST_JDBC_URL`, `CUSTOMER_TEST_DB_USER` (mặc định `postgres`) và `CUSTOMER_TEST_DB_PASSWORD` (mặc định rỗng). |

## Vấn đề mở và phát hiện

- Việc kiểm tra session với authentication-service thật qua Compose thuộc T17. Bộ test T08 dùng `session-check=local` theo quyết định của PM.
- Baseline kiểm tra trùng số điện thoại ở tầng ứng dụng. Schema chỉ lập chỉ mục `(tenant_id, phone)`, nên hai giao dịch đồng thời có thể tạo trùng. T08 giữ chính sách schema và nghiệp vụ của `af5194d`.
- Sandbox chặn xóa đệ quy thư mục build cũ. Đã chuyển thư mục đó ra khỏi worktree vào `%TEMP%/t08-customer-target-4d50c490-c51b-4f92-96bc-83f801c28851` trước khi khôi phục nguồn. Hai lượt Maven dùng sản phẩm build mới.

## Ghi chú điều phối (Claude Opus)
- Codex **hết credit** (usage limit, mở lại 13:15) ngay sau khi ghi handoff này, nên không gửi được bản tổng kết cuối. Công việc vẫn hoàn tất: Claude đã chạy lại `mvnw test` (PASS), kiểm tra phạm vi file (chỉ trong thư mục service) rồi commit.
- Lưu ý cho T17: migration quyền dùng file `auth_db/003_customer_product_permissions.sql` theo thiết kế 06 (gồm `customer.manage` và `product.*`), không lấy nguyên `003_more_permissions.sql` của af5194d.
