# Handoff 17 (T17): hạ tầng (compose, Dockerfile, gateway, CI, initdb, auth 003)

- **Trạng thái:** HOÀN THÀNH. Chưa commit. Mọi kiểm chứng ở §5 PASS.
- **Người thực hiện:** Codex (`gpt-6.2-astra`, medium) sửa file. Codex **hết credit** (usage limit) trước khi kiểm chứng xong và trước khi viết handoff. Claude Opus (điều phối) review diff, bổ sung `customer-service` vào matrix CI, chạy toàn bộ kiểm chứng và viết file này.
- **Phạm vi:** chỉ file hạ tầng. Không sửa Java của service nào (ngoài test gateway).
- **Căn cứ:** 06 §3 "Hạ tầng (T17)", §4, §6; mục "Needs from T17" của 07–16.

## 1. File

| File | Thay đổi |
|---|---|
| `services/Dockerfile` | Build context là gốc repo. Copy và `mvn install` `ragpos-common` trước khi `package` service. Bỏ layer `dependency:go-offline` (không chạy được trước khi có ragpos-common); vẫn giữ cache mount `/root/.m2`, secret `maven_settings`, `proxy_ca`. |
| `Dockerfile` (gốc) | Cài `ragpos-common` trước, build `*-service/` và `api-gateway/`; copy thêm jar customer, product, payment. Bỏ layer go-offline theo từng pom. |
| `compose.yaml`, `compose.local.yaml` | Thêm `customer-service` (8087), `product-service` (8086). inventory, customer, order, payment, report build bằng `services/Dockerfile`. `payment-service` bỏ profile `payments` (luôn chạy). Thêm env JWT/secret/URL/outbox/scheduler (bảng §3). |
| `.env.example`, `cloud.env.example` | Thêm `JWT_ISSUER`, `INTERNAL_AUTH_SECRET`, `PAYMENT_WEBHOOK_SECRET`, `PAYMENT_MOCK_ENABLED`, credential cũ của inventory/product/order, cổng customer/product/payment. Bỏ `PAYMENT_SERVICE_URL=false`. Chỉ placeholder rỗng. |
| `services/api-gateway/src/main/resources/application.yaml` | Route mới (bảng §4), api-docs customer. |
| `services/api-gateway/src/test/.../ApiGatewayApplicationTests.java`, `GatewayOpenApiTests.java` | Kiểm tra route mới và danh sách api-docs. |
| `infra/postgres/initdb/10-ragpos.sh` | Sau bootstrap và configure-roles, chạy mọi `/db/migrations/<db>/[0-9]*.sql` theo thứ tự tên (`LC_ALL=C`) vào database trùng tên thư mục. |
| `infra/postgres/migrations/auth_db/003_customer_product_permissions.sql` (mới) | Seed `product.read`, `product.manage`, `product.export`, `customer.manage`; gán cho OWNER và MANAGER. `ON CONFLICT DO NOTHING`, ghi `schema_migrations`. |
| `infra/postgres/checks/verify_auth_003.psql` (mới) | Kiểm tra phiên bản 003, 4 quyền, 8 ánh xạ vai trò. |
| `infra/postgres/checks/verify.psql` | Cập nhật số bảng/cột vì initdb giờ chạy migration (product 7 bảng, inventory 15 bảng, tổng 60); gọi thêm `verify_auth_003`, `verify_product_003`, `verify_inventory_004`. |
| `infra/postgres/checks/smoke_inventory.psql` | Tạo `stock_count_sessions` trước `stock_counts` vì migration inventory 004 thêm FK. |
| `infra/postgres/README.md`, `migrations/README.md` | Ghi chú initdb tự chạy migration. |
| `.github/workflows/verify.yml` | Xem §6. |

## 2. Checklist "Needs from T17"

| Nguồn | Yêu cầu | Trạng thái |
|---|---|---|
| 07 | Service dùng ragpos-common phải build cùng `ragpos-common` | Xong (`services/Dockerfile`, Dockerfile gốc, CI) |
| 08 | customer-service vào compose, gateway `/api/customers/**`, api-docs | Xong |
| 09 | inventory: `INTERNAL_AUTH_SECRET`, `ORDER_SERVICE_URL`, `RESERVATION_HOLD_MINUTES=15`, `RAGPOS_OUTBOX_ENABLED=false` | Xong |
| 10 | inventory gọi order `/internal/returns/**` qua secret chung | Xong (cùng env) |
| 11 | order: URL inventory/product/customer, `ORDER_PRODUCT_CREDENTIAL` (product cấu hình credential cho `order-service`), `ORDER_OUTBOX_ENABLED` + `REPORT_EVENTS_URL` | Xong |
| 12 | `ORDER_QR_RETRY_ENABLED=true`, `PAYMENT_SERVICE_URL`, `INVENTORY_SERVICE_URL` | Xong |
| 13 | payment: `ORDER_SERVICE_URL`, `INVENTORY_SERVICE_URL`, `PAYMENT_WEBHOOK_SECRET`, `PAYMENT_MOCK_ENABLED`, `PAYMENT_QR_EXPIRY_MINUTES=10` (< hold 15), route `/api/payments/**` | Xong. `PAYMENT_MOCK_ENABLED` mặc định `false` trong compose, `.env.example` đặt `true` cho demo |
| 14 | payment outbox → report (`RAGPOS_OUTBOX_ENABLED=true`, `REPORT_EVENTS_URL`) | Xong |
| 15 | `ORDER_RETURNS_REFUND_RETRY_ENABLED=true`, route `/api/returns(/**)` | Xong (route về order-service) |
| 16 | report: JWT, secret, `RAGPOS_SESSION_CHECK=remote`, URL auth/order/payment; gateway `/api/reports/**`; CI PG + `REPORT_TEST_JDBC_URL` + hậu tố `IntegrationTest.xml` | Xong |
| 06 §6.6 | auth 003 seed `product.*`, `customer.manage` | Xong |
| 15 | `sales.return.approve` chỉ có ở OWNER | **Không đổi** (không có trong quyết định PM; MANAGER cần cấp riêng) |

## 3. Env theo service (compose)

Mọi service dùng ragpos-common nhận `JWT_SECRET`, `JWT_ISSUER` (mặc định `ragpos-auth`), `INTERNAL_AUTH_SECRET` (cùng giá trị) và session check `remote` (`RAGPOS_SESSION_CHECK` hoặc `RAGPOS_SECURITY_SESSIONCHECK`, Spring relaxed binding nên tương đương). auth-service nhận cùng `INTERNAL_AUTH_SECRET` để kiểm `X-Internal-Secret` của `verify-session`.

| Service | Env riêng |
|---|---|
| api-gateway | `CUSTOMER_SERVICE_URL`, `PRODUCT_SERVICE_URL`, `PAYMENT_SERVICE_URL`, `REPORT_SERVICE_URL` (tên container) |
| inventory | `AUTHENTICATION_SERVICE_URL`, `PRODUCT_SERVICE_URL`, `ORDER_SERVICE_URL`, `RESERVATION_HOLD_MINUTES=15`, `RAGPOS_OUTBOX_ENABLED=false`, `INVENTORY_INTERNAL_SERVICE_CREDENTIAL`, map `inventory.internal-auth.credentials.product-service` qua `SPRING_APPLICATION_JSON` |
| product | `INVENTORY_SERVICE_URL`, `PRODUCT_INTERNAL_SERVICE_CREDENTIAL`, map `product.internal-auth.credentials` cho `order-service` và `inventory-service` |
| customer | `AUTHENTICATION_SERVICE_URL` |
| order | URL product/inventory/customer/payment/auth, `ORDER_PRODUCT_CREDENTIAL`, `PAYMENT_INTERNAL_TOKEN`, `ORDER_OUTBOX_ENABLED=true`, `REPORT_EVENTS_URL=http://report-service:8085/internal/events`, `ORDER_QR_RETRY_ENABLED=true`, `ORDER_RETURNS_REFUND_RETRY_ENABLED=true` |
| payment | `ORDER_SERVICE_URL`, `INVENTORY_SERVICE_URL`, `AUTH_SERVICE_URL`, `REPORT_EVENTS_URL`, `RAGPOS_OUTBOX_ENABLED=true`, `PAYMENT_WEBHOOK_SECRET`, `PAYMENT_MOCK_ENABLED`, `PAYMENT_QR_EXPIRY_MINUTES=10`, `PAYMENT_INTERNAL_TOKEN` |
| report | `AUTHENTICATION_SERVICE_URL`, `ORDER_SERVICE_URL`, `PAYMENT_SERVICE_URL` |

`PAYMENT_INTERNAL_TOKEN`, `PAYMENT_WEBHOOK_SECRET`, các credential cũ và `INTERNAL_AUTH_SECRET` là biến bắt buộc (`:?`); compose dừng nếu thiếu.

## 4. Gateway

| Path | Service | Ghi chú |
|---|---|---|
| `/api/orders(/**)`, `/api/returns(/**)` | order-service | Giữ nguyên path |
| `/api/customers(/**)` | customer-service | |
| `/api/products(/**)`, `/api/categories(/**)` | product-service | |
| `/api/payments(/**)` | payment-service | Gồm webhook public và mock confirm/fail |
| `/api/reports(/**)` | report-service | |
| `/api-docs/customer-service` | customer `/v3/api-docs` | Thêm vào danh sách springdoc |

Mọi route mới giữ nguyên path (không `StripPrefix`), khớp `@RequestMapping` của controller. Không route `/internal/**`.

## 5. Kiểm chứng (Claude Opus, 2026-12-17)

| Bước | Lệnh | Kết quả |
|---|---|---|
| Compose | `docker compose --env-file <.env.example + cloud.env.example, placeholder> -f compose.yaml config -q`; tương tự `compose.local.yaml` với `.env.example` | Cả hai PASS. Hai file cấu hình cùng tập service và env |
| Gateway | `services/api-gateway: ./mvnw -B -q test` | 4/4 PASS |
| initdb sạch | `postgres:16` mount `infra/postgres` như `compose.local.yaml`, đủ `*_DB_PASSWORD` | 7 migration chạy (auth 002, 003; inventory 002–004; product 002–003), "init process complete" |
| Chạy lại migration | Lặp mọi file migration lần hai trong container | PASS, không lỗi; vẫn 8 ánh xạ vai trò (không trùng) |
| Kiểm tra DB | `verify_auth_003.psql`, `verify.psql`, `smoke.psql` | Cả ba PASS |
| CI giả lập customer/inventory | `CUSTOMER_TEST_JDBC_URL` / `INVENTORY_TEST_JDBC_URL` trỏ DB vừa initdb | customer 9/9, inventory 100/100, 0 skip |
| Build image | `docker compose -f compose.yaml build inventory-service customer-service order-service payment-service report-service product-service api-gateway` | PASS: 7 image built (5 service dùng ragpos-common qua `services/Dockerfile`, product và gateway dùng Dockerfile riêng) |

## 6. CI (`verify.yml`)

- Job DB: thêm secret CI cho biến bắt buộc mới; bước "repeated bootstrap" chạy lại cả `10-ragpos.sh` (bootstrap + migration) rồi `verify.psql`.
- Job service: matrix thêm `customer-service` (điều phối bổ sung; Codex đã viết bước nhưng quên thêm vào matrix). Cài `ragpos-common` cho customer, inventory, order, payment, report. PostgreSQL cho order, payment, report, customer, inventory; customer/inventory chạy `bootstrap.psql` (+ migration inventory) trước test. Thêm `REPORT_TEST_JDBC_URL`, `CUSTOMER_TEST_*`, `INVENTORY_TEST_*`. Bước "Require PostgreSQL integration tests" nhận cả `*IntegrationTest.xml` và `*IntegrationTests.xml`.
- `product-service` vẫn **không** có trong matrix (sẵn có trước T17).

## 7. Needs from T18 (E2E)

1. Tạo `.env` từ `.env.example` (+ `cloud.env.example` nếu dùng `compose.yaml`), điền mọi secret; `JWT_SECRET` ≥ 32 byte; `PAYMENT_MOCK_ENABLED=true`.
2. DB local: `compose.local.yaml` với `.env.local-db`; volume mới thì initdb tự chạy migration. Volume cũ phải chạy `10-ragpos.sh` thủ công (idempotent).
3. Người dùng MANAGER cần cấp riêng `sales.return.approve` nếu test duyệt trả hàng không dùng OWNER.
4. Đi qua gateway: cash, QR (mock confirm), trả hàng + nhập kho trả, báo cáo/CSV.

## 8. Vấn đề mở cho T19

1. `SPRING_APPLICATION_JSON` chứa placeholder `${...}` (viết `$$` trong compose) để Spring tự resolve; hoạt động nhưng khó đọc. Không có test khởi động container thật.
2. Bỏ layer `dependency:go-offline` làm mất cache layer Docker theo pom; build vẫn dùng cache mount Maven nên chậm hơn không đáng kể khi có cache.
3. `payment-service` giờ luôn chạy (bỏ profile `payments`) và order bắt buộc `PAYMENT_INTERNAL_TOKEN`; môi trường cloud cũ cần bổ sung biến này.
4. initdb chỉ chạy khi volume rỗng; không có cơ chế migration cho DB đã tồn tại ngoài chạy tay script.
5. Default URI trong gateway yaml cho route mới là `localhost:<port>` (khác `order-service:8083` của route cũ); compose ghi đè nên không ảnh hưởng container.
