# Phase 1 · Product Service (Backend) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.
> **Trạng thái (Đợt 14A):** *Implemented* & *Verified internally + PostgreSQL 17.10* (`services/product-service` `61/61` pass, 0 skipped gồm `ProductFoundationPostgresIntegrationTest` [5] & `ProductPostgresIntegrationTest` [6]; migration `product_db/002–003` + `verify_product_002/003` + rerun đạt). *Pending external integration:* Auth quyền `product.*` (`XN-AUTH-01`), Gateway route `/api/products/**` & `/api/categories/**` (`XN-DB-01`), service-to-service auth (`XN-AUTH-03`).

**Goal:** Xây dựng hoàn chỉnh `services/product-service` (Spring Boot 4.1.1 / Java 21) kết nối `product_db`, đáp ứng `FR-PROD01–08` (`P01–P16`), phục hồi đầy đủ khởi tạo tồn ban đầu (cả mức `0` lẫn mức dương), cung cấp API quản trị, xuất Excel, tra cứu trạng thái lệnh chống lặp, API nội bộ xác thực theo danh tính service và cấu hình route qua `api-gateway`.

**Architecture:** Áp dụng Clean Architecture và pattern `JdbcClient` giống `order-service`: tách rõ `domain` (pure Java rules cho 10 đơn vị, giá nguyên VND dương, chuẩn hóa SKU/barcode), `application` (command/query use cases + ports), `adapter/in/web` (REST controllers + `ApiErrorResponse` + xác thực service nội bộ theo ma trận quyền), `adapter/out/persistence` (`JdbcClient` trực tiếp trên `product_db`) và `adapter/out/client` (`AuthProfileClient`, `InventoryProvisionClient`). Dùng `operation_requests` cục bộ cho `G3`, `product_initial_stock_intents` + `@Scheduled` recovery sweeper cho `FR-PROD06` (cả tồn `0` và tồn dương).

**Tech Stack:** Java 21, Spring Boot 4.1.1 (`webmvc`, `jdbc`/`data-jpa`, `scheduling`, `validation`, `actuator`), PostgreSQL 16 (`product_db`, role `ragpos_product_app`), JUnit 5, Mockito, Spring MockMvc.

**Spec:** [`docs/requirements/product-inventory-spec.md`](../requirements/product-inventory-spec.md) (§4, §5, §9, §10) · Roadmap: [`00-overview-roadmap.md`](00-overview-roadmap.md).

## Global Constraints

- Một tenant là một hộ kinh doanh; **không tin `tenantId` từ FE**, chỉ lấy từ phiên đã xác minh qua Auth (`G1`).
- Không truy cập trực tiếp `inventory_db` hay `auth_db`; chỉ đọc/ghi `product_db`.
- Không sửa baseline `infra/postgres/sql/02_product.sql`; mọi bổ sung schema đi qua migration đánh số `infra/postgres/migrations/product_db/002_product_spec_extensions.sql` ghi phiên bản vào `ragpos_meta.schema_migrations`.
- 10 đơn vị cố định (`P06–P08`): `cai`, `chai`, `lon`, `hop`, `goi`, `tui`, `thung`, `bo` (`quantity_scale = 0`); `kg`, `lit` (`quantity_scale = 3`). Cố định vĩnh viễn sau tạo.
- Giá bán (`P09–P10`): số nguyên VND dương (`> 0`, phần thập phân `= 0`, tối đa `NUMERIC(18,2)`), `currency = 'VND'`, không làm tròn ngầm.
- SKU (`P01–P03`): tối đa 60 ký tự, trim + UPPERCASE trước khi so trùng; rỗng thì tự sinh `SP000001`, `SP000002`… theo từng tenant, bỏ qua mọi mã đã dùng; cố định sau tạo.
- Barcode (`P04–P05`): tùy chọn, tối đa 80 ký tự chữ/số, trim, rỗng → `NULL`, giữ số `0` đầu; mã từng gán cho sản phẩm X trong hộ không bao giờ được gán cho sản phẩm Y cùng hộ.
- Mọi lệnh ghi yêu cầu `Idempotency-Key` (`request_key`, tối đa 128 ký tự) so `request_hash` chuẩn hóa (`G3`).
- Thống nhất 4 trạng thái khởi tạo tồn ban đầu trên `product_initial_stock_intents`: `PENDING` (vừa tạo/chưa gửi hoặc đang gửi), `RETRY_REQUIRED` (lỗi mạng/tạm thời, cho phép cả sweeper nền lẫn thử lại thủ công bằng **cùng `stock_in_request_key`**), `SUCCEEDED` (trạng thái cuối, Inventory đã xác nhận — không bao giờ bị ghi đè ngược bởi lỗi đến muộn), `FAILED` (lỗi nghiệp vụ dứt điểm — **không** tự retry bởi sweeper nền, nhưng cho phép người có quyền khắc phục nguyên nhân và **chủ động thử lại thủ công** bằng khóa mới và `attempt_version + 1` trên cùng `product_id` theo `V2-02` & `V3-05`).
- Phân loại lỗi API cho `G3` (`V2-01`, `V3-02`): `ApiErrorResponse` bắt buộc kèm `rejectionClass` gồm 5 giá trị tường minh (`DEFINITIVE_BUSINESS_REJECTION` | `IDEMPOTENCY_CONFLICT` | `IN_PROGRESS` | `TRANSIENT_OR_UNCERTAIN` | `AUTH_OR_PERMISSION`) để FE không suy đoán máy móc từ HTTP status code. Đặc biệt: `409 IDEMPOTENCY_CONFLICT` dùng class riêng **`IDEMPOTENCY_CONFLICT`** (tuyệt đối **không** gắn `DEFINITIVE_BUSINESS_REJECTION` vì payload replay lệch không chứng minh thao tác gốc đã thất bại), còn `409 IDEMPOTENCY_IN_PROGRESS` dùng **`IN_PROGRESS`**.

## Review Focus

1. **Race condition sinh SKU tự động & backfill SKU an toàn (`P01–P03`, `V2-03`):** Hai request cùng hộ đồng thời tạo hàng để trống SKU hoặc gửi cùng SKU `" sp000001 "` → một mã thủ công thắng, hai mã tự sinh khác nhau và bỏ qua `SP000001` đã dùng; backfill migration xử lý an toàn hộ chỉ có SKU thủ công (không lỗi `NULL`), hộ chưa có sản phẩm, và SKU có chuỗi số vượt `BIGINT` (`SP99999999999999999999`) mà không overflow hay giảm sequence khi chạy lại (test ở Task 1, Task 3 & Task 7).
2. **Bảo lưu barcode cũ sau khi đổi, xóa về NULL hoặc ngừng bán (`P04–P05`):** Sản phẩm X đổi barcode `00A1` → `00B2` → `NULL`, sau đó gán `00A1` hoặc `00B2` cho sản phẩm Y cùng hộ → bị từ chối `409 BARCODE_RESERVED`; tra cứu bán hàng theo `00A1`/`00B2` không trả về X; X đổi lại về chính `00A1` của mình vẫn hợp lệ và ghi lịch sử (test ở Task 4 & Task 5).
3. **Phục hồi khởi tạo tồn `0`/dương từ cả `RETRY_REQUIRED` lẫn `FAILED` & chống race (`FR-PROD06`, `P13–P14`, `V2-02`, `V2-06`):** Quản lý chỉ có `product.manage` tạo hàng tồn `0` khi Inventory lỗi → `ZERO_BALANCE_INIT` ở `RETRY_REQUIRED` (hoặc `FAILED`), phục hồi thủ công bằng `product.manage` (đề xuất cần chốt `XN-AUTH-06`, không cấp `inventory.stock_in`); tồn dương vẫn bắt buộc `inventory.stock_in`. Chủ động thử lại từ `FAILED` đổi sang `stock_in_request_key` mới nhưng giữ nguyên `product_id` và vẫn chống nhập trùng tại Inventory; scheduler và manual retry đồng thời bị khóa dòng/lease không tạo 2 phiếu; lỗi đến muộn không ghi đè `SUCCEEDED`; replay `POST /api/products` luôn đọc trạng thái `initialStockStatus` hiện hành (test ở Task 6).
4. **Phân quyền tra cứu operation & xác thực service-to-service (`G1`, `G3`, `V2-05`):** `GET /api/products/operations/{operationType}/{requestKey}` xác minh quyền theo từng `operationType`, tenant và phạm vi actor (không coi `requestKey` là bằng chứng phân quyền); API nội bộ `/internal/products/**` xác minh danh tính service từ credential/token (chỉ `inventory-service` và `order-service`) (test ở Task 1, Task 3 & Task 7).
5. **Chặn ghi đè đồng thời & chuẩn bị hợp đồng chốt giá `P15` (`FR-PROD04`, `P15`, `V2-07`):** Sửa sản phẩm với `expectedVersion` cũ → `409 VERSION_CONFLICT`; `/internal/products/batch-lookup` trả `sellingPrice`, `status`, `unitCode`, `quantityScale`, `version` và `priceUpdatedAt` (cập nhật mỗi khi đổi giá hoặc trạng thái bán) làm nền cho cơ chế kiểm tra 2 bước của `P15` ở Plan 06 (test ở Task 5 & Task 7).

## Điểm chưa chốt cần xác nhận trước khi thực thi

- `[CẦN CHỐT - XN-AUTH-01]` Nhóm Auth xác nhận mã quyền `product.read`, `product.manage`, `product.export` và seed cho `OWNER`, `MANAGER` trong `auth_db`.
- `[CẦN CHỐT - XN-AUTH-03]` Chuẩn xác thực danh tính service-to-service (đề xuất: per-service credential map `serviceId -> secret` hoặc service JWT từ Auth, không dùng 1 secret chung + header tự khai).
- `[ĐÃ CHỐT - XN-AUTH-06]` **Quyền thử lại thủ công cho `ZERO_BALANCE_INIT` (`V2-06`):** Thống nhất toàn bộ BE/Controller/FE dùng `product.manage` cho `ZERO_BALANCE_INIT` (không cấp thêm `inventory.stock_in` cho Quản lý; kết hợp sweeper nền tự động) và bắt buộc `inventory.stock_in` cho `POSITIVE_INITIAL_STOCK`.
- `[CẦN CHỐT - XN-GATEWAY-01]` Đường đi FE–Auth–Gateway (Gateway bổ sung route `/api/auth/**`, `/api/products/**`, `/api/categories/**` không dùng `StripPrefix`, đồng bộ CORS hoặc proxy same-origin từ Next.js; không tự sửa Auth).
- `[CẦN CHỐT - XN-DB-01]` Cổng `product-service` (`8086`) và bỏ `StripPrefix=2` của route `/api/inventory/**` kèm bảo toàn `/api/inventory/status`.
- `[CẦN CHỐT - XN-DB-02]` Review migration `infra/postgres/migrations/product_db/002_product_spec_extensions.sql` (7 bảng `public`, cột `attempt_actor_id` giữ actor ổn định theo `D3-03`, backfill barcode và backfill SKU an toàn tràn `BIGINT`).

---

## File Structure

- **Migration & Infra:**
  - Create: `infra/postgres/migrations/product_db/002_product_spec_extensions.sql`
  - Create: `infra/postgres/checks/verify_product_002.psql` (kiểm tra schema mở rộng sau migration — tách riêng với `verify.psql` baseline)
  - Modify: `services/api-gateway/src/main/resources/application.yaml` (thêm route `/api/products/**`, `/api/categories/**`; không expose `/internal/**`)
  - Modify: `compose.local.yaml`, `compose.yaml`, `.github/workflows/verify.yml` (thêm `product-service` khi triển khai)
- **Service Bootstrap (`services/product-service/`):**
  - Create: `services/product-service/pom.xml`, `Dockerfile`, `mvnw`, `mvnw.cmd`, `.mvn/wrapper/*`
  - Create: `services/product-service/src/main/resources/application.yaml`
  - Create: `services/product-service/src/main/java/com/ragpos/product_service/ProductServiceApplication.java`
- **Domain (`com.ragpos.product_service.domain.*`):**
  - Create: `domain/model/UnitDefinition.java`, `ProductStatus.java`, `CategoryStatus.java`, `InitialStockIntentType.java`, `InitialStockStatus.java`, `ProductException.java`
  - Create: `domain/service/ProductValidator.java`
- **Application (`com.ragpos.product_service.application.*`):**
  - Create: `application/port/out/CategoryStore.java`, `ProductStore.java`, `InitialStockStore.java`, `InventoryProvisionClient.java`, `OperationLookupStore.java`
  - Create: `application/command/ManageCategory.java` (`FR-PROD05`)
  - Create: `application/command/CreateProduct.java` (`FR-PROD01–03`, `FR-PROD06`)
  - Create: `application/command/UpdateProduct.java` (`FR-PROD04`)
  - Create: `application/command/RetryInitialStock.java` (`FR-PROD06`, `P13–P14`, cả tồn `0` & tồn dương + recovery sweeper)
  - Create: `application/query/QueryProducts.java` (`FR-PROD07`, `FR-PROD08`, tra cứu `operation_requests` cho `G3`)
- **Adapters (`com.ragpos.product_service.adapter.*`):**
  - Create: `adapter/out/client/AuthProfileClient.java` (chuyển tiếp `Cookie` + `Authorization` tới `GET /api/auth/me`)
  - Create: `adapter/out/client/HttpInventoryProvisionClient.java` (gọi Inventory internal API kèm service credential)
  - Create: `adapter/out/persistence/OperationRequestSupport.java`, `SkuSequenceGenerator.java`, `JdbcCategoryStore.java`, `JdbcProductStore.java`, `JdbcInitialStockStore.java`
  - Create: `adapter/in/scheduler/InitialStockRecoveryScheduler.java` (`@Scheduled` phục hồi `PENDING` quá hạn / `RETRY_REQUIRED` sau restart)
  - Create: `adapter/in/web/GlobalExceptionHandler.java`, `ApiErrorResponse.java`, `InternalServiceAuthInterceptor.java`
  - Create: `adapter/in/web/CategoryController.java`, `ProductController.java`, `InternalProductController.java`
- **Tests (`services/product-service/src/test/java/com/ragpos/product_service/` & `services/api-gateway/src/test/`):**
  - Create: `adapter/out/client/AuthProfileClientTest.java`, `adapter/in/web/InternalServiceAuthInterceptorTest.java`
  - Create: `domain/service/ProductValidatorTest.java`, `adapter/in/web/CategoryControllerTest.java`
  - Create: `adapter/out/persistence/SkuSequenceGeneratorTest.java`, `adapter/out/persistence/OperationLookupAuthorizationTest.java`
  - Create: `application/command/CreateProductTest.java`, `UpdateProductTest.java`, `RetryInitialStockTest.java`
  - Create: `adapter/in/web/ProductControllerTest.java`, `ProductPostgresIntegrationTest.java`
  - Create: `services/api-gateway/src/test/java/com/ragpos/api_gateway/GatewayRoutingRegressionTest.java`

---

### Task 1: Khởi tạo `product-service`, Xác thực Phiên & Service, và Migration `002_product_spec_extensions.sql`

**Files:**
- Create: `services/product-service/pom.xml`, `Dockerfile`, `src/main/resources/application.yaml`, `ProductServiceApplication.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/adapter/out/client/AuthProfileClient.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/adapter/in/web/InternalServiceAuthInterceptor.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/adapter/in/web/ApiErrorResponse.java`, `GlobalExceptionHandler.java`
- Create: `infra/postgres/migrations/product_db/002_product_spec_extensions.sql`
- Create: `infra/postgres/checks/verify_product_002.psql`
- Test: `services/product-service/src/test/java/com/ragpos/product_service/adapter/out/client/AuthProfileClientTest.java`
- Test: `services/product-service/src/test/java/com/ragpos/product_service/adapter/in/web/InternalServiceAuthInterceptorTest.java`

**Interfaces:**
- Consumes: `authentication-service` `GET /api/auth/me` (đã verified nhận cả cookie `ragpos_access_token` lẫn header `Authorization: Bearer` qua `AuthCookieService`).
- Produces:
  - `AuthProfileClient.authenticate(String authorizationHeader, String cookieHeader)` -> `Profile(UUID userId, UUID tenantId, String role, Set<String> permissions, boolean mustChangePassword, boolean mustSetupPin)` với `allows(String)` và `isOwner()`.
  - `InternalServiceAuthInterceptor` xác minh credential gắn định danh service (`ServiceCallerIdentity(String serviceId)` — không tin `X-Source-Service` tự khai), kiểm tra quyền theo endpoint (chỉ `inventory-service` và `order-service` được gọi `/internal/products/**`).
  - `ApiErrorResponse(Instant timestamp, int status, String code, String rejectionClass, String message, Map<String, String> fieldErrors)` (trong đó `rejectionClass` gồm 5 giá trị: `DEFINITIVE_BUSINESS_REJECTION`, `IDEMPOTENCY_CONFLICT`, `IN_PROGRESS`, `TRANSIENT_OR_UNCERTAIN`, `AUTH_OR_PERMISSION` phục vụ `V2-01` & `V3-02`).

- [ ] **Step 1: Viết failing tests trong `AuthProfileClientTest` và `InternalServiceAuthInterceptorTest`**

**Test Scenarios (TDD — RED → GREEN, mỗi `@Test` phải có assertion cụ thể, không viết thân hàm chỉ chứa comment):**
1. `AuthProfileClientTest.authenticatesWithCookieOrBearerAndRejectsMissingOrInactiveSession`:
   - *Precondition:* Local stub HTTP server mô phỏng `GET /api/auth/me` trả `200` với `role="OWNER", permissions=["product.read"], mustChangePassword=false, mustSetupPin=false` khi nhận `Cookie: ragpos_access_token=tok` hoặc `Authorization: Bearer tok`; trả `200` với `tenantId=null` cho `admin-tok`; trả `401` cho token không hợp lệ.
   - *Action & Assertions:* Gọi `authenticate(null, null)` → `assertThrows(ResponseStatusException.class)` status `401`; gọi `authenticate(null, "ragpos_access_token=tok")` → `assertEquals("OWNER", profile.role())`, `assertTrue(profile.allows("product.read"))`, `assertTrue(profile.isOwner())`; gọi `authenticate("Bearer admin-tok", null)` → status `403`.
   - *RED:* Fail biên dịch/chạy do chưa có `AuthProfileClient`.
2. `InternalServiceAuthInterceptorTest.enforcesCredentialBoundCallerIdentity`:
   - *Precondition:* Cấu hình allowed callers cho `/internal/products/**` = `{"inventory-service", "order-service"}`.
   - *Action & Assertions:* (a) Thiếu credential → `assertThrows(ProductException.class)` với `status=401, code="INVALID_INTERNAL_CREDENTIAL"`; (b) Credential hợp lệ gắn cho `report-service` dù gửi kèm header giả `X-Source-Service: inventory-service` → `assertThrows(ProductException.class)` với `status=403, code="INTERNAL_SERVICE_FORBIDDEN"`; (c) Credential hợp lệ gắn cho `inventory-service` → `assertTrue(preHandle(...))` và attribute request chứa `ServiceCallerIdentity("inventory-service")`.
   - *RED:* Fail biên dịch/chạy do chưa có `InternalServiceAuthInterceptor`.

- [ ] **Step 2: Chạy tests xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=AuthProfileClientTest,InternalServiceAuthInterceptorTest` (từ `services/product-service`)
Expected: FAIL do chưa có `AuthProfileClient` và `InternalServiceAuthInterceptor`.

- [ ] **Step 3: Dựng skeleton `product-service`, implement `AuthProfileClient`, `InternalServiceAuthInterceptor`, `GlobalExceptionHandler` và viết `002_product_spec_extensions.sql` + `verify_product_002.psql`**
  - Copy cấu trúc `pom.xml`/`Dockerfile`/`mvnw` từ `services/order-service` (`SERVER_PORT:8086`, `ddl-auto: validate`, `open-in-view: false`, bật `@EnableScheduling`).
  - `002_product_spec_extensions.sql` (theo khuôn `002_seed_auth_catalog.sql`, `BEGIN; SET LOCAL ROLE ragpos_product_app; ... ragpos_meta.schema_migrations; COMMIT;`):
    - Nạp `operation_requests` giống `infra/postgres/sql/common/operation_requests.sql`.
    - Thêm trên `products`: `version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0)` và `price_updated_at TIMESTAMPTZ NOT NULL DEFAULT now()` (cập nhật mỗi khi đổi `selling_price` hoặc `status` — chuẩn bị hợp đồng `P15` `V2-07`).
    - Tạo `product_sku_sequences(tenant_id UUID PRIMARY KEY, last_number BIGINT NOT NULL DEFAULT 0 CHECK (last_number >= 0))` + **backfill an toàn chống `NULL` & overflow `BIGINT` (`V2-03`)**:
      - Chỉ parse các SKU khớp regex `^SP[0-9]{1,18}$` (tối đa 18 chữ số `999,999,999,999,999,999 < BIGINT MAX`), bỏ qua an toàn mọi SKU nhập tay không theo mẫu hoặc có chuỗi số `>= 19` chữ số; dùng `COALESCE(MAX(...), 0)` cho hộ chỉ có SKU thủ công; dùng `ON CONFLICT (tenant_id) DO UPDATE SET last_number = GREATEST(product_sku_sequences.last_number, EXCLUDED.last_number)` để chạy lại không bao giờ làm giảm sequence. Hộ chưa có sản phẩm sẽ khởi tạo `0` khi tạo hàng lần đầu (`INSERT ... ON CONFLICT DO NOTHING`).
    - Tạo `product_barcode_history(history_id UUID PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id UUID NOT NULL, product_id UUID NOT NULL, barcode VARCHAR(80) NOT NULL, is_current BOOLEAN NOT NULL, changed_by UUID NOT NULL, changed_at TIMESTAMPTZ NOT NULL DEFAULT now(), UNIQUE (tenant_id, barcode), FOREIGN KEY (tenant_id, product_id) REFERENCES products(tenant_id, product_id))` + **backfill** toàn bộ `products` hiện có có `barcode IS NOT NULL` vào `product_barcode_history(is_current = true)` (`ON CONFLICT DO NOTHING`).
    - Tạo `product_change_logs(log_id UUID PRIMARY KEY DEFAULT gen_random_uuid(), tenant_id UUID NOT NULL, product_id UUID NOT NULL, action VARCHAR(30) NOT NULL, before_data JSONB, after_data JSONB, actor_user_id UUID NOT NULL, occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(), FOREIGN KEY (tenant_id, product_id) REFERENCES products(tenant_id, product_id))`.
    - Tạo `product_initial_stock_intents`:
      - `product_id UUID PRIMARY KEY`, `tenant_id UUID NOT NULL`, `intent_type VARCHAR(30) NOT NULL CHECK (intent_type IN ('ZERO_BALANCE_INIT','POSITIVE_INITIAL_STOCK'))`, `create_request_key VARCHAR(128) NOT NULL`, `stock_in_request_key VARCHAR(128) NOT NULL`, `attempt_version BIGINT NOT NULL DEFAULT 1 CHECK (attempt_version >= 1)` (tăng mỗi lần manual retry từ `FAILED` xoay khóa mới — `V3-05`), `initial_quantity NUMERIC(18,3) NOT NULL CHECK (initial_quantity >= 0)`, `CHECK ((intent_type = 'ZERO_BALANCE_INIT' AND initial_quantity = 0) OR (intent_type = 'POSITIVE_INITIAL_STOCK' AND initial_quantity > 0))`, `status VARCHAR(25) NOT NULL CHECK (status IN ('PENDING','RETRY_REQUIRED','SUCCEEDED','FAILED'))`, `inventory_voucher_id UUID`, `attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0)`, `lease_token UUID` (token duy nhất của worker đang giữ lease — chống worker hết hạn ghi đè worker mới kể cả khi cùng `stock_in_request_key` — `V3-05`), `locked_until TIMESTAMPTZ`, `next_retry_at TIMESTAMPTZ`, `last_error_code VARCHAR(60)`, `last_error TEXT`, `created_by UUID NOT NULL`, `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`, `updated_at TIMESTAMPTZ NOT NULL DEFAULT now()`, `UNIQUE (tenant_id, product_id)`, `FOREIGN KEY (tenant_id, product_id) REFERENCES products(tenant_id, product_id)`.
  - `verify_product_002.psql` (`V2-04`, `V3-07`): chạy **ngay sau khi áp dụng `002_product_spec_extensions.sql` trên baseline 2 bảng**, kiểm tra chính xác **7 bảng `public`** theo tên (`categories`, `products`, `operation_requests`, `product_sku_sequences`, `product_barcode_history`, `product_change_logs`, `product_initial_stock_intents`), cột `version` & `price_updated_at` trên `products`, cột `attempt_version` & `lease_token` trên `product_initial_stock_intents`, các unique index/FK/CHECK, kết quả backfill barcode/SKU và bản ghi `002_product_spec_extensions` trong `ragpos_meta.schema_migrations`.

- [ ] **Step 4: Chạy tests xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=AuthProfileClientTest,InternalServiceAuthInterceptorTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(product): bootstrap product-service, auth/service interceptors, and migration 002`)

---

### Task 2: Domain Validator (`P01–P10`) & Quản lý Danh mục (`FR-PROD05`, `P11–P12`)

**Files:**
- Create: `services/product-service/src/main/java/com/ragpos/product_service/domain/model/UnitDefinition.java`, `ProductStatus.java`, `CategoryStatus.java`, `ProductException.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/domain/service/ProductValidator.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/application/port/out/CategoryStore.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/application/command/ManageCategory.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/adapter/out/persistence/JdbcCategoryStore.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/adapter/in/web/CategoryController.java`
- Test: `services/product-service/src/test/java/com/ragpos/product_service/domain/service/ProductValidatorTest.java`
- Test: `services/product-service/src/test/java/com/ragpos/product_service/adapter/in/web/CategoryControllerTest.java`

**Interfaces:**
- Consumes: `AuthProfileClient.Profile`.
- Produces:
  - `UnitDefinition.fromCode(String unitCode)` -> `UnitDefinition` (`cai/chai/lon/hop/goi/tui/thung/bo` scale `0`; `kg/lit` scale `3`).
  - `ProductValidator`: `normalizeProductName(String)`, `normalizeOptionalSku(String)`, `normalizeOptionalBarcode(String)`, `validateSellingPriceVnd(BigDecimal)`, `validateQuantityForUnit(BigDecimal, UnitDefinition)`, `normalizeCategoryName(String)`.
  - REST `CategoryController` (`/api/categories`): `GET`, `POST`, `PATCH /{categoryId}`, `POST /{categoryId}/deactivate`, `POST /{categoryId}/activate`.

- [ ] **Step 1: Viết failing tests trong `ProductValidatorTest` và `CategoryControllerTest`**

```java
@Test
void validatesUnitsPricesSkuBarcodeAndQuantityScalePerSpec() {
    assertEquals(0, UnitDefinition.fromCode("chai").quantityScale());
    assertEquals(3, UnitDefinition.fromCode("kg").quantityScale());
    assertThrows(ProductException.class, () -> UnitDefinition.fromCode("piece"));
    assertThrows(ProductException.class, () -> ProductValidator.validateSellingPriceVnd(BigDecimal.ZERO));
    assertThrows(ProductException.class, () -> ProductValidator.validateSellingPriceVnd(new BigDecimal("-100")));
    assertThrows(ProductException.class, () -> ProductValidator.validateSellingPriceVnd(new BigDecimal("12.5")));
    assertEquals(new BigDecimal("12500"), ProductValidator.validateSellingPriceVnd(new BigDecimal("12500")));
    assertEquals("SP000001", ProductValidator.normalizeOptionalSku(" sp000001 ").orElseThrow());
    assertEquals("0012", ProductValidator.normalizeOptionalBarcode(" 0012 ").orElseThrow());
    assertTrue(ProductValidator.normalizeOptionalBarcode("   ").isEmpty());
    assertThrows(ProductException.class, () -> ProductValidator.validateQuantityForUnit(new BigDecimal("1.25"), UnitDefinition.CHAI));
    assertThrows(ProductException.class, () -> ProductValidator.validateQuantityForUnit(new BigDecimal("1.2345"), UnitDefinition.KG));
    assertEquals(new BigDecimal("1.25"), ProductValidator.validateQuantityForUnit(new BigDecimal("1.25"), UnitDefinition.KG));
}
```
Và trong `CategoryControllerTest` (standalone `MockMvc`):
- `GET /api/categories` với `product.read` → `200`; thiếu quyền → `403`.
- `POST /api/categories` với tên trắng hoặc > 150 ký tự → `400`; trùng tên cùng hộ → `409 CATEGORY_NAME_DUPLICATE`.
- `POST /api/categories/{id}/deactivate` và `/activate` với `product.manage` → `200`, chỉ đổi `status` (`ACTIVE ↔ INACTIVE`), không xóa bản ghi.

- [ ] **Step 2: Chạy tests xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=ProductValidatorTest,CategoryControllerTest`
Expected: FAIL do chưa có các class `UnitDefinition`, `ProductValidator`, `CategoryController`.

- [ ] **Step 3: Implement `UnitDefinition`, `ProductValidator`, `ManageCategory`, `JdbcCategoryStore`, `CategoryController`**

- [ ] **Step 4: Chạy tests xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=ProductValidatorTest,CategoryControllerTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(product): add domain validator and flat category management`)

---

### Task 3: Chống lặp (`OperationRequestSupport`) & Sinh SKU tuần tự theo hộ (`P01–P03`)

**Files:**
- Create: `services/product-service/src/main/java/com/ragpos/product_service/adapter/out/persistence/OperationRequestSupport.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/adapter/out/persistence/SkuSequenceGenerator.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/application/port/out/OperationLookupStore.java`
- Test: `services/product-service/src/test/java/com/ragpos/product_service/adapter/out/persistence/SkuSequenceGeneratorTest.java`

**Interfaces:**
- Consumes: `JdbcClient`, bảng `operation_requests`, `product_sku_sequences`, `products`.
- Produces:
  - `OperationRequestSupport.claimOrReplay(UUID tenantId, String operationType, String requestKey, String requestHash, UUID actorUserId)` -> `ClaimResult(boolean claimed, UUID operationId, String status, String existingResultJson)` (dùng `INSERT ... ON CONFLICT DO NOTHING` serialization theo unique index; nếu bản ghi đang `PROCESSING` với **cùng `request_hash`** trong transaction khác thì chờ commit/rollback hoặc trả `409 IDEMPOTENCY_IN_PROGRESS` với **`rejectionClass = IN_PROGRESS`**; nếu **khác `request_hash`** — bất kể bản ghi gốc đang `PROCESSING`, `SUCCEEDED` hay `FAILED` — trả `409 IDEMPOTENCY_CONFLICT` với **`rejectionClass = IDEMPOTENCY_CONFLICT`**, tuyệt đối không gán `DEFINITIVE_BUSINESS_REJECTION` và không lộ dữ liệu của actor khác — `V3-02`).
  - `OperationLookupStore.findByKey(UUID tenantId, String operationType, String requestKey, UUID actorUserId, boolean isOwner, Set<String> permissions)` -> `Optional<OperationStatusView(String operationType, String requestKey, String status, UUID resourceId, String resourceCode, String initialStockStatus, String errorCode, String rejectionClass, String errorMessage, Instant updatedAt)>`:
    - Chỉ chấp nhận 6 `operationType` chuẩn của Product (xem bảng chuẩn §1.6 của [00-overview-roadmap.md](00-overview-roadmap.md), `V3-03`): `CREATE_PRODUCT`, `UPDATE_PRODUCT`, `CHANGE_PRODUCT_STATUS`, `CREATE_CATEGORY`, `UPDATE_CATEGORY`, `RETRY_INITIAL_STOCK` (loại khác trả `400`).
    - Kiểm tra quyền theo đúng nghiệp vụ gốc: 5 loại đầu yêu cầu `product.manage`; riêng **`RETRY_INITIAL_STOCK`** đọc `intent_type` của sản phẩm mục tiêu từ `product_initial_stock_intents` rồi kiểm tra quyền động (`ZERO_BALANCE_INIT` → `product.manage` [chờ chốt `XN-AUTH-06`]; `POSITIVE_INITIAL_STOCK` → `inventory.stock_in`) — **không** đòi `product.manage` máy móc khi nhân sự hợp lệ chỉ có `inventory.stock_in` (`V3-03`).
    - Phạm vi dữ liệu dùng đúng cột `operation_requests.actor_user_id`: `OWNER` xem toàn hộ, vai trò khác chỉ xem bản ghi `actor_user_id = currentUser`.
  - `SkuSequenceGenerator.nextAvailableSku(UUID tenantId)` -> `String` (`SP000001`, bỏ qua mọi mã đã tồn tại trong hộ, kể cả `DISCONTINUED`).

- [ ] **Step 1: Viết failing tests `SkuSequenceGeneratorTest` và `OperationLookupAuthorizationTest`**

**Test Scenarios (TDD — RED do hành vi chưa cài đặt, không chỉ thiếu class → GREEN):**
1. `SkuSequenceGeneratorTest.skipsExistingManualOrDiscontinuedSkuInSameTenantAndIsolatesTenants`:
   - *Precondition:* `tenantA` đã có SKU `SP000001` (`status=DISCONTINUED`) và `last_number=0`; `tenantB` chưa có sản phẩm nào.
   - *Action & Assertions:* `assertEquals("SP000002", generator.nextAvailableSku(tenantA))`, `assertEquals("SP000001", generator.nextAvailableSku(tenantB))`.
   - *RED:* Stub trả sai mã hoặc chưa bỏ qua `SP000001` làm assertion fail trước khi implement.
2. `OperationLookupAuthorizationTest.enforcesPermissionActorTenantAndDynamicRetryInitialStockScope` (`V2-05`, `V3-03`):
   - *Precondition:* `CREATE_PRODUCT` key `k1` thuộc `(tenantA, actor_user_id=manager1)`; `RETRY_INITIAL_STOCK` key `k2` của `POSITIVE_INITIAL_STOCK` thuộc `(tenantA, actor_user_id=warehouseStaff1)` (chỉ có `inventory.stock_in`, không có `product.manage`); `RETRY_INITIAL_STOCK` key `k3` của `ZERO_BALANCE_INIT` thuộc `(tenantA, actor_user_id=manager1)`.
   - *Action & Assertions:*
     - `manager2` cùng hộ tra `k1` → `403`/`404`; `ownerA` tra `k1` → `200` trả `status`, `resourceId`, `initialStockStatus` hiện hành; `ownerB` (hộ khác) tra `k1` → `404`.
     - `warehouseStaff1` (chỉ có `inventory.stock_in`) tra `k2` (`POSITIVE_INITIAL_STOCK`) → `200`; `warehouseStaff1` tra `k3` (`ZERO_BALANCE_INIT`) → `403` (theo đề xuất `XN-AUTH-06`); `manager1` (chỉ có `product.manage`) tra `k2` → `403`.
     - User bị thu hồi `product.manage` tra `k1` của chính mình → `403`; truyền `operationType="TOGGLE_STATUS"` hoặc `"UNKNOWN"` → `400`.
   - *RED:* Fail assertion phân quyền/phạm vi trước khi implement `OperationLookupStore`.

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=SkuSequenceGeneratorTest,OperationLookupAuthorizationTest`
Expected: FAIL do chưa có `SkuSequenceGenerator` và `OperationLookupStore`.

- [ ] **Step 3: Implement `OperationRequestSupport`, `OperationLookupStore` và `SkuSequenceGenerator`**
  - `SkuSequenceGenerator`: `INSERT INTO product_sku_sequences(tenant_id, last_number) VALUES (:tenantId, 0) ON CONFLICT DO NOTHING`, sau đó `SELECT last_number FROM product_sku_sequences WHERE tenant_id = :tenantId FOR UPDATE`; tăng `n` cho tới khi `NOT EXISTS (SELECT 1 FROM products WHERE tenant_id = :tenantId AND sku = formattedSku)` (`String.format("SP%06d", n)`), cập nhật `last_number = n`.
  - **Đồng thời giữa nhập tay SKU và tự sinh SKU (`V2-03`, `V3-04`):** Khi người dùng nhập tay SKU có dạng `^SP[0-9]{1,18}$`, transaction tạo sản phẩm cũng khóa `product_sku_sequences FOR UPDATE` trước khi `INSERT INTO products`. Bắt SQLSTATE `23505` phải **đọc tên constraint** (`PSQLException.getServerErrorMessage().getConstraint()`): chỉ ánh xạ `products_tenant_id_sku_key` / unique index `(tenant_id, sku)` thành `409 SKU_ALREADY_EXISTS` cho mã tay (hoặc vòng lặp thử `n+1` cho mã tự sinh); phân biệt rạch ròi với constraint của `product_barcode_history` (`409 BARCODE_RESERVED`) và `operation_requests` (`409 IDEMPOTENCY_CONFLICT`).

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=SkuSequenceGeneratorTest,OperationLookupAuthorizationTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(product): add idempotency lookup support and tenant SKU sequence generator`)

---

### Task 4: Tạo sản phẩm (`FR-PROD01–03`, `P01–P12`) với bảo lưu barcode & idempotency

**Files:**
- Create: `services/product-service/src/main/java/com/ragpos/product_service/application/port/out/ProductStore.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/application/command/CreateProduct.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/adapter/out/persistence/JdbcProductStore.java`
- Test: `services/product-service/src/test/java/com/ragpos/product_service/application/command/CreateProductTest.java`

**Interfaces:**
- Consumes: `ProductValidator`, `SkuSequenceGenerator`, `OperationRequestSupport`, `CategoryStore`.
- Produces:
  - `CreateProduct.execute(Command cmd)` -> `CreateProductResult(UUID productId, String sku, String barcode, String productName, String unitCode, int quantityScale, BigDecimal sellingPrice, String currency, String status, long version, InitialStockIntentType initialStockIntentType, InitialStockStatus initialStockStatus, BigDecimal initialQuantity, String stockInRequestKey)`.

- [ ] **Step 1: Viết failing tests trong `CreateProductTest`**

**Executable Test Example + Test Scenarios (TDD — RED → GREEN):**
```java
@Test
void createsProductWithAutoSkuAndReplaysSameIdSkuAndLiveInitialStockStatus() {
    var cmd = new CreateProduct.Command(tenantA, ownerId, Set.of("product.manage"), "key-1",
            "Nước suối", null, "0012", "chai", new BigDecimal("10000"), null, null);
    var first = createProduct.execute(cmd);
    assertEquals("SP000001", first.sku());
    assertEquals("0012", first.barcode());
    assertEquals("ACTIVE", first.status());

    var replay = createProduct.execute(cmd);
    assertEquals(first.productId(), replay.productId());
    assertEquals("SP000001", replay.sku());
}
```
Các test method bổ sung bắt buộc có assertion đầy đủ (`V2-08`, `V3-02`):
- `rejectsIdempotencyConflictWithDedicatedClassAcrossSucceededProcessingAndFailed`: gửi cùng `key-1` nhưng `sellingPrice = 12000` khi bản ghi gốc ở `SUCCEEDED`, `PROCESSING` hoặc `FAILED` → đều `assertThrows(ProductException.class)` với `status=409, code="IDEMPOTENCY_CONFLICT", rejectionClass="IDEMPOTENCY_CONFLICT"` (tuyệt đối không trả `DEFINITIVE_BUSINESS_REJECTION` và không tạo sản phẩm thứ hai).
- `rejectsInactiveOrCrossTenantCategory`: gán `categoryId` ở trạng thái `INACTIVE` hoặc thuộc `tenantB` → `assertThrows(ProductException.class)` với `status=400/404, rejectionClass="DEFINITIVE_BUSINESS_REJECTION"`, `products` không được ghi.
- `rejectsReservedBarcodeBelongingToAnotherProduct`: `barcode = "00A1"` đã tồn tại trong `product_barcode_history` của sản phẩm khác cùng hộ → `assertThrows(ProductException.class)` với `status=409, code="BARCODE_RESERVED", rejectionClass="DEFINITIVE_BUSINESS_REJECTION"`.
- `replayReflectsUpdatedInitialStockStatusAfterStep2Completes` (`V2-02`): lần 1 Inventory lỗi làm intent ở `RETRY_REQUIRED`; sau khi manual retry chuyển intent sang `SUCCEEDED`, gọi lại `POST /api/products` với cùng `create_request_key` → trả đúng `productId` cũ và **`initialStockStatus = SUCCEEDED`** (đọc live từ `product_initial_stock_intents`, không đọc bản cache cũ trong `operation_requests.result_data`).

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=CreateProductTest`
Expected: FAIL do chưa có `CreateProduct`.

- [ ] **Step 3: Implement `CreateProduct` và `JdbcProductStore.createProduct(...)`**
  - Trong 1 `@Transactional`: claim `operation_requests` → kiểm tra danh mục `ACTIVE` cùng tenant (nếu `categoryId != null`) → sinh hoặc kiểm tra SKU → kiểm tra barcode chưa tồn tại trong `product_barcode_history` cùng tenant → chèn `products`, `product_barcode_history` (nếu có barcode), `product_change_logs`, và **luôn chèn `product_initial_stock_intents`** (`ZERO_BALANCE_INIT` với `initial_quantity = 0` khi không nhập tồn đầu hoặc nhập `0`; `POSITIVE_INITIAL_STOCK` với `initial_quantity > 0` khi nhập tồn đầu dương) ở trạng thái `PENDING` → cập nhật `operation_requests` thành `SUCCEEDED` kèm `result_data`.

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=CreateProductTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(product): implement product creation with SKU, barcode reservation, and initial stock intent`)

---

### Task 5: Sửa sản phẩm, vòng đời `ACTIVE ↔ DISCONTINUED` & Tra cứu (`FR-PROD04`, `FR-PROD07`)

**Files:**
- Create: `services/product-service/src/main/java/com/ragpos/product_service/application/command/UpdateProduct.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/application/query/QueryProducts.java`
- Modify: `services/product-service/src/main/java/com/ragpos/product_service/adapter/out/persistence/JdbcProductStore.java`
- Test: `services/product-service/src/test/java/com/ragpos/product_service/application/command/UpdateProductTest.java`

**Interfaces:**
- Consumes: `ProductValidator`, `ProductStore`.
- Produces:
  - `UpdateProduct.update(UpdateCommand cmd)` -> `ProductView` (kiểm tra `expectedVersion`, khóa bất biến `sku`/`unitCode`/`quantityScale`, bảo lưu barcode cũ khi đổi/xóa, ghi `product_change_logs`).
  - `UpdateProduct.changeStatus(UUID tenantId, UUID actorId, UUID productId, ProductStatus targetStatus, long expectedVersion, String requestKey)` -> `ProductView`.
  - `QueryProducts.search(SearchFilter filter)` -> `PagedResult<ProductView>` (tìm ID, tên, SKU, barcode hiện hành; lọc `categoryId`, `status`; chế độ `POS` chỉ trả `ACTIVE`, chế độ `INVENTORY` trả cả `DISCONTINUED`).

- [ ] **Step 1: Viết failing tests trong `UpdateProductTest`**

**Test Scenarios (TDD — RED → GREEN, mỗi scenario cài thành `@Test` riêng với assertion cụ thể):**
1. `UpdateProductTest.preservesOldBarcodesOnChangeOrClearAndRejectsStaleVersion`:
   - *Precondition:* Sản phẩm X (`tenantA`, `barcode="00A1"`, `version=0`).
   - *Action & Assertions:* Đổi barcode X sang `"00B2"` (`expectedVersion=0`) → `version=1`; xóa barcode về `null` (`expectedVersion=1`) → `version=2`; kiểm tra `product_barcode_history` còn cả `"00A1"` và `"00B2"` với `is_current=false`; tra cứu POS (`activeOnly=true`) theo `"00A1"` và `"00B2"` trả rỗng; gán `"00A1"` hoặc `"00B2"` cho sản phẩm Y cùng hộ → `assertThrows(409, "BARCODE_RESERVED")`; sửa X lại với `expectedVersion=1` cũ → `assertThrows(409, "VERSION_CONFLICT")`.
   - *RED:* Fail biên dịch/chạy do chưa có `UpdateProduct`.
2. `UpdateProductTest.discontinuesAndReactivatesAndUpdatesPriceTimestamp`:
   - *Precondition:* Sản phẩm X (`ACTIVE`, `sellingPrice=20000`, `priceUpdatedAt=t0`).
   - *Action & Assertions:* Ngừng bán → `status=DISCONTINUED` và `priceUpdatedAt > t0`; cập nhật giá `25000` → `priceUpdatedAt` tăng tiếp (`V2-07`); mở bán lại → `status=ACTIVE`, giữ nguyên `productId`, `sku`, `unitCode`, `quantityScale`, `sellingPrice=25000`.
   - *RED:* Fail biên dịch/chạy do chưa có `UpdateProduct`.

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=UpdateProductTest`
Expected: FAIL do chưa có `UpdateProduct`.

- [ ] **Step 3: Implement `UpdateProduct`, `QueryProducts` và SQL trong `JdbcProductStore`**
  - Cập nhật barcode của X: đặt `is_current = false` trên dòng hiện hành cũ; nếu barcode mới từng thuộc chính X thì cập nhật `is_current = true` và `changed_at = now()`, nếu thuộc sản phẩm khác thì ném `409 BARCODE_RESERVED`, nếu mới hoàn toàn thì chèn `is_current = true`.
  - Optimistic locking: `UPDATE products SET ..., version = version + 1, updated_at = now() WHERE tenant_id = :tenantId AND product_id = :productId AND version = :expectedVersion`.

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=UpdateProductTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(product): implement product updates, barcode history, lifecycle, and search`)

---

### Task 6: Phục hồi Khởi tạo Tồn ban đầu (Cả `0` lẫn Dương) & Recovery Sweeper (`FR-PROD06`, `P13–P14`)

**Files:**
- Create: `services/product-service/src/main/java/com/ragpos/product_service/application/port/out/InventoryProvisionClient.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/adapter/out/client/HttpInventoryProvisionClient.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/application/command/RetryInitialStock.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/adapter/in/scheduler/InitialStockRecoveryScheduler.java`
- Modify: `services/product-service/src/main/java/com/ragpos/product_service/application/command/CreateProduct.java`
- Test: `services/product-service/src/test/java/com/ragpos/product_service/application/command/RetryInitialStockTest.java`

**Interfaces:**
- Consumes: Inventory internal endpoints (Plan 02 Task 3, xác thực bằng service credential của `product-service`):
  - `POST /internal/inventory/balances/initialize` (khởi tạo `S=0`, idempotent theo `stock_in_request_key` & `(tenant_id, product_id)`)
  - `POST /internal/inventory/initial-stock` (nhập tồn đầu dương, idempotent theo `stock_in_request_key`, tối đa 1 lần/sản phẩm)
  - `GET /internal/inventory/operations/{operationType}/{requestKey}?tenantId=...` (tra kết quả khi không chắc bước trước đã ghi hay chưa)
- Produces:
  - `RetryInitialStock.retryForProduct(UUID tenantId, UUID actorId, Set<String> permissions, UUID productId)` -> `InitialStockStatusView(UUID productId, InitialStockIntentType intentType, InitialStockStatus status, BigDecimal initialQuantity, UUID inventoryVoucherId, String lastError)`.
  - `RetryInitialStock.sweepPendingAndRetryableIntents(Instant now)` -> `int` (chạy bởi `InitialStockRecoveryScheduler` mỗi 30 giây, xử lý các bản ghi `PENDING` quá 15 giây hoặc `RETRY_REQUIRED` tới lịch `next_retry_at`).

- [ ] **Step 1: Viết failing tests trong `RetryInitialStockTest`**

**Test Scenarios (TDD — RED → GREEN, phủ `F01`, `F02`, `V2-02`, `V2-06`, `V3-05`):**
1. `RetryInitialStockTest.enforcesUnifiedPermissionsForZeroAndPositiveRetry` (`V2-06`):
   - *Precondition:* Quản lý chỉ có `{"product.manage"}`; Nhân viên kho chỉ có `{"inventory.stock_in"}`.
   - *Action & Assertions:* (a) Quản lý tạo hàng với `initialQuantity = 5` → `assertThrows(403)` trước khi tạo sản phẩm; (b) Quản lý tạo hàng với `initialQuantity = 0` khi Inventory timeout → sản phẩm được tạo với `intentType=ZERO_BALANCE_INIT, status=RETRY_REQUIRED`; Quản lý gọi `retryForProduct` → thành công (`status=SUCCEEDED`, gọi `balances/initialize`); (c) Nhân viên kho không có `product.manage` gọi `retryForProduct` trên `ZERO_BALANCE_INIT` → `403` (theo phương án thống nhất đề xuất `XN-AUTH-06`); (d) Quản lý gọi `retryForProduct` trên `POSITIVE_INITIAL_STOCK` → `403`.
2. `RetryInitialStockTest.recoversFromFailedByRotatingKeyAndAttemptVersionWhileBlockingAutoSweep` (`V2-02`, `V3-05`):
   - *Precondition:* Intent `POSITIVE_INITIAL_STOCK` (`productId=p1, initialQuantity=5, stockInRequestKey="init-pos:p1:v1", attemptVersion=1`) nhận lỗi nghiệp vụ dứt điểm (`409`) → `status = FAILED`.
   - *Action & Assertions:* (a) `sweepPendingAndRetryableIntents(now)` **bỏ qua** `FAILED` (trả `0`, không retry vô hạn); (b) Chủ hộ khắc phục nguyên nhân và gọi `retryForProduct(tenant, owner, {"inventory.stock_in"}, p1)` → tăng `attemptVersion = 2`, xoay khóa mới `"init-pos:p1:v2"`, cấp `leaseToken` mới trên **cùng `productId = p1`** và **commit TX1 trước khi gọi HTTP**; Inventory thành công → `status = SUCCEEDED, inventoryVoucherId != null`, không tạo sản phẩm thứ hai.
3. `RetryInitialStockTest.fencesLeaseTokenAndAttemptVersionAcrossAllConcurrencyRaces` (`V3-05` — 7 kịch bản bắt buộc):
   - *(1) Manual retry vs scheduler đồng thời:* Khi manual đang giữ `leaseToken=L1, lockedUntil > now`, sweeper bỏ qua; manual thứ 2 song song nhận `409 INITIAL_STOCK_RETRY_IN_PROGRESS`.
   - *(2) Lease hết hạn và worker khác tiếp quản cùng `stock_in_request_key`:* Worker 1 (`L1`) treo quá `locked_until`; Worker 2 tiếp quản nhận `L2` mới (vẫn giữ `init-pos:p1:v1, attemptVersion=1`); Worker 1 tỉnh dậy ghi lỗi với điều kiện `lease_token = L1` → `affectedRows = 0`, **không** giải phóng lease `L2` và **không** ghi đè trạng thái của Worker 2.
   - *(3) Phản hồi lỗi muộn của lần thử A (`v1, L1`) đến sau khi lần thử B (`v2, L2`) đã bắt đầu:* Worker A cập nhật lỗi với `WHERE ... AND stock_in_request_key='init-pos:p1:v1' AND attempt_version=1 AND lease_token=L1 AND status<>'SUCCEEDED'` → `affectedRows = 0`, bỏ qua sạch lỗi cũ, không chạm bản ghi B.
   - *(4) Phản hồi lỗi đến sau `SUCCEEDED`:* Bất kỳ phản hồi lỗi muộn nào sau khi intent đã `SUCCEEDED` → `affectedRows = 0`, trạng thái vẫn `SUCCEEDED` và giữ nguyên `inventory_voucher_id`.
   - *(5) Phản hồi thành công đến muộn (sau khi lease đã hết hạn hoặc worker khác đã nhận `L2`):* Worker A nhận `200 { voucherId }` từ Inventory nhưng `UPDATE ... WHERE lease_token = L1` trả `affectedRows = 0` → **không bỏ rơi kết quả**, khóa dòng `FOR UPDATE`, đối chiếu với Inventory theo `(tenantId, productId)` / `v1` và đồng bộ intent sang `SUCCEEDED` kèm `inventory_voucher_id`, xóa `lease_token`/`locked_until`.
   - *(6) Hai `requestKey` khác nhau (`v1` và `v2`) cùng tham chiếu một lần nhập tồn ban đầu:* Nếu `v1` đã ghi ở Inventory, khi `v2` gọi sang nhận `409 INITIAL_STOCK_ALREADY_RECORDED`, Product tra cứu Inventory theo `(tenantId, productId)` / `v1` và đồng bộ `SUCCEEDED`, không tạo phiếu `STOCK_IN` thứ hai.
   - *(7) Không giữ transaction DB trong lúc gọi HTTP:* Xác nhận `TX1` (claim lease) đã commit trước khi `InventoryProvisionClient` được gọi và `TX2` (record outcome) mở riêng sau khi HTTP trả về.

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=RetryInitialStockTest`
Expected: FAIL do hành vi fence/retry chưa được cài đặt.

- [ ] **Step 3: Implement `InventoryProvisionClient`, `HttpInventoryProvisionClient`, `RetryInitialStock`, `InitialStockRecoveryScheduler` và nối vào `CreateProduct`**
  - **Quy tắc phân quyền thống nhất (`V2-06`, chờ xác nhận `XN-AUTH-06`):** kiểm tra đồng nhất ở cả Application Service, Controller, Operation Lookup (`V3-03`) và FE:
    - `intentType == ZERO_BALANCE_INIT`: yêu cầu **`product.manage`** (không cấp thêm `inventory.stock_in` cho Quản lý).
    - `intentType == POSITIVE_INITIAL_STOCK`: yêu cầu **`inventory.stock_in`**.
  - **Phân biệt 3 định danh & quy trình 2 transaction ngắn không giữ DB lock khi gọi HTTP (`V3-05`):**
    - *Định danh nghiệp vụ bất biến:* `(tenant_id, product_id)` — tối đa 1 lần nhập tồn đầu.
    - *Định danh lần thử nghiệp vụ:* `(stock_in_request_key, attempt_version)` — giữ nguyên cho `PENDING`/`RETRY_REQUIRED`, chỉ tăng `attempt_version` & xoay khóa `v{attempt_version}` khi manual retry từ `FAILED`.
    - *Định danh chủ sở hữu lease hiện tại:* `(lease_token, locked_until)` — sinh `UUID.randomUUID()` mới ở mọi lần claim (kể cả khi worker mới tiếp quản cùng `stock_in_request_key` sau hết lease).
    - **TX1 (Claim & commit trước HTTP):** khóa `product_initial_stock_intents FOR UPDATE`; nếu `status == SUCCEEDED` trả ngay; nếu `locked_until > now()` ném `409 INITIAL_STOCK_RETRY_IN_PROGRESS`; nếu `status == FAILED` (chỉ manual retry, sweeper bỏ qua!) tăng `attempt_version`, đổi `stock_in_request_key` sang `init-pos:{productId}:v{attemptVersion}` / `init0:{productId}:v{attemptVersion}`, đặt `status = PENDING`; gán `lease_token = myLeaseToken, locked_until = now() + 30s, attempt_count = attempt_count + 1` rồi **COMMIT TX1**.
    - **Ngoài TX (HTTP sang Inventory):** tra cứu `GET /internal/inventory/operations/{INIT_ZERO_BALANCE|INITIAL_STOCK}/{key}` hoặc gọi endpoint khởi tạo tương ứng.
    - **TX2 (Ghi kết quả có fence `V3-05`):**
      - *Kết quả lỗi (`RETRY_REQUIRED`/`FAILED`):* `UPDATE product_initial_stock_intents SET status = :nextStatus, locked_until = NULL, lease_token = NULL, next_retry_at = :nextRetry, last_error_code = :code, last_error = :msg, updated_at = now() WHERE tenant_id = :t AND product_id = :p AND stock_in_request_key = :myKey AND attempt_version = :myAttemptVersion AND lease_token = :myLeaseToken AND status <> 'SUCCEEDED'`. Nếu `affectedRows == 0` → bỏ qua phản hồi lỗi cũ, đọc lại trạng thái hiện hành từ DB.
      - *Kết quả thành công (hoặc `409 INITIAL_STOCK_ALREADY_RECORDED`):* cập nhật kèm fence trước; nếu `affectedRows == 0` (thành công đến muộn sau hết lease/đổi worker) → khóa dòng `FOR UPDATE`, nếu `status <> 'SUCCEEDED'` thì đối chiếu bằng chứng `voucherId`/trạng thái từ Inventory theo `(tenant_id, product_id)` và chuyển `status = 'SUCCEEDED', inventory_voucher_id = :voucherId, lease_token = NULL, locked_until = NULL` để tuyệt đối không mất dấu giao dịch kho đã commit.
  - Replay `POST /api/products` luôn join/đọc trạng thái live từ `product_initial_stock_intents` (không đọc cache cũ).

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=RetryInitialStockTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(product): implement recoverable zero and positive initial stock with crash recovery sweeper`)

---

### Task 7: REST Controllers (Public, Export `FR-PROD08`, Operation Lookup, Internal) & Gateway Regression

**Files:**
- Create: `services/product-service/src/main/java/com/ragpos/product_service/adapter/in/web/ProductController.java`
- Create: `services/product-service/src/main/java/com/ragpos/product_service/adapter/in/web/InternalProductController.java`
- Modify: `services/api-gateway/src/main/resources/application.yaml` (khi được duyệt)
- Test: `services/product-service/src/test/java/com/ragpos/product_service/adapter/in/web/ProductControllerTest.java`
- Test: `services/product-service/src/test/java/com/ragpos/product_service/ProductPostgresIntegrationTest.java`
- Test: `services/api-gateway/src/test/java/com/ragpos/api_gateway/GatewayRoutingRegressionTest.java`

**Interfaces:**
- Produces (Public REST qua Gateway):
  - `GET /api/products` (`product.read`) — phân trang + lọc `q`, `categoryId`, `status`, trả kèm `initialStockIntentType`, `initialStockStatus`, `initialQuantity`.
  - `GET /api/products/export` (`product.read` + `product.export`) — toàn bộ kết quả lọc qua mọi trang, chỉ cột Product (`sku`, `barcode`, `productName`, `categoryName`, `unitCode`, `sellingPrice`, `currency`, `status`), không có cột kho (`P16`).
  - `GET /api/products/{productId}` (`product.read`) — chi tiết + lịch sử thay đổi gần đây.
  - `GET /api/products/operations/{operationType}/{requestKey}` — tra kết quả lệnh theo `G3` khi FE timeout, áp dụng đúng ma trận quyền chuẩn §1.6 của [00-overview-roadmap.md](00-overview-roadmap.md) (`V2-05`, `V3-03`): 5 loại Product/Category (`CREATE_PRODUCT`, `UPDATE_PRODUCT`, `CHANGE_PRODUCT_STATUS`, `CREATE_CATEGORY`, `UPDATE_CATEGORY`) yêu cầu `product.manage`; riêng **`RETRY_INITIAL_STOCK`** kiểm tra quyền động theo `intent_type` (`product.manage` cho `ZERO_BALANCE_INIT` [chờ chốt `XN-AUTH-06`]; `inventory.stock_in` cho `POSITIVE_INITIAL_STOCK` — không chặn nhân sự kho hợp lệ chỉ có `inventory.stock_in`). Phạm vi actor kiểm tra trên `operation_requests.actor_user_id`.
  - `POST /api/products` (`product.manage`, + `inventory.stock_in` nếu `initialQuantity > 0`, header `Idempotency-Key`, `operation_type = CREATE_PRODUCT`).
  - `PUT /api/products/{productId}` (`product.manage`, bắt buộc `expectedVersion`, header `Idempotency-Key`, `operation_type = UPDATE_PRODUCT`).
  - `POST /api/products/{productId}/discontinue` & `POST /api/products/{productId}/reactivate` (`product.manage`, header `Idempotency-Key`, `operation_type = CHANGE_PRODUCT_STATUS`).
  - `POST /api/products/{productId}/initial-stock/retry` (header `Idempotency-Key`, `operation_type = RETRY_INITIAL_STOCK`, chấp nhận cả `RETRY_REQUIRED` lẫn `FAILED` — `product.manage` cho `ZERO_BALANCE_INIT`, `inventory.stock_in` cho `POSITIVE_INITIAL_STOCK` theo `V2-02`/`V2-06`).
- Produces (Internal REST bảo vệ bởi `InternalServiceAuthInterceptor`, **không** expose trên `api-gateway`):
  - `GET /internal/products/{productId}?tenantId=...` — trả `productId`, `sku`, `barcode`, `productName`, `unitCode`, `quantityScale`, `sellingPrice`, `currency`, `status`, `version`, `priceUpdatedAt`.
  - `POST /internal/products/batch-lookup` (`tenantId`, `productIds[]`) — trả map snapshot đầy đủ (gồm `sellingPrice`, `status`, `version`, `priceUpdatedAt` phục vụ `P15` `V2-07` & `V3-06`).
  - `GET /internal/products/lookup?tenantId=...&q=...&barcode=...&activeOnly=...`.

- [ ] **Step 1: Viết failing tests trong `ProductControllerTest`, `ProductPostgresIntegrationTest` và `GatewayRoutingRegressionTest`**
  - `ProductControllerTest`:
    - `401` khi thiếu phiên; `403` khi nhân viên kho gọi `POST/PUT /api/products`, `GET /api/products/export` hoặc tra `CREATE_PRODUCT` trên `/api/products/operations/...`; `403` khi `SYSTEM_ADMIN` (`tenantId=null`) gọi bất kỳ API nào.
    - `201` khi tạo thành công; `409` khi xung đột version/SKU/barcode (`DEFINITIVE_BUSINESS_REJECTION`) và `409 IDEMPOTENCY_CONFLICT` với `rejectionClass = "IDEMPOTENCY_CONFLICT"` (`V3-02`); `200` khi `GET /api/products/operations/CREATE_PRODUCT/{key}` đúng quyền/actor; `200` khi nhân viên kho chỉ có `inventory.stock_in` tra `GET /api/products/operations/RETRY_INITIAL_STOCK/{key}` của `POSITIVE_INITIAL_STOCK` do chính mình tạo (`V3-03`); `403`/`404` khi `manager2` tra khóa của `manager1` hoặc tra sai `operationType` (`V2-05`).
    - `POST /api/products/{id}/initial-stock/retry`: kiểm tra đồng nhất quyền `ZERO_BALANCE_INIT` (`product.manage`) và `POSITIVE_INITIAL_STOCK` (`inventory.stock_in`) từ cả `RETRY_REQUIRED` và `FAILED`.
  - `ProductPostgresIntegrationTest` (`@EnabledIfEnvironmentVariable(named = "PRODUCT_TEST_JDBC_URL", matches = ".+")`):
    - **Backfill & Migration đúng trình tự (`V2-03`, `V2-04`, `V3-07`, `F20`):** (a) DB sạch: baseline (`02_product.sql` — 2 bảng) → áp dụng `002_product_spec_extensions.sql` → kiểm chứng ngay `verify_product_002.psql` (đúng **7 bảng `public`**); (b) DB đã có sẵn dữ liệu hỗn hợp gồm: tenant A có SKU `SP000005` + SKU thủ công `COCA-330` + SKU chuỗi số quá dài `SP99999999999999999999999` (23 chữ số > `BIGINT`) + barcode `00A1`, tenant B chỉ có SKU thủ công `MY-SKU-1`, tenant C chưa có sản phẩm → chạy `002` không lỗi `NULL` hay `22003`, kiểm tra `tenantA.last_number = 5`, `tenantB.last_number = 0`, `product_barcode_history` có `00A1`; (c) tăng sequence tenant A lên `10` rồi chạy lại `002` lần 2 → `last_number` vẫn `10` (không giảm).
    - **Concurrency SKU (`V2-03`, `V3-04`):**
      - 2 thread tạo cùng SKU tay `" sp000001 "` → chỉ 1 thắng, thread còn lại nhận `409 SKU_ALREADY_EXISTS` (khớp đúng constraint SKU, không nhầm `BARCODE_RESERVED`).
      - **Kiểm chứng đủ 2 nhánh thứ tự transaction cho `manual("SP000006")` vs `auto` khi `last_number = 5` (`V3-04`):**
        - *Nhánh 1 (điều phối `CountDownLatch` cho manual commit trước):* manual nhận `"SP000006"`, auto kế tiếp bỏ qua `"SP000006"` và nhận `"SP000007"`, `last_number = 7`.
        - *Nhánh 2 (điều phối `CountDownLatch` cho auto commit trước):* auto nhận `"SP000006"` (`last_number = 6`), manual nhận `409 SKU_ALREADY_EXISTS`.
        - *Stress test tự do (không ép thứ tự):* khẳng định kết quả rơi vào đúng 1 trong 2 nhánh hợp lệ trên, `0` SKU trùng trong tenant, không tái sử dụng SKU cũ, `last_number` không bao giờ giảm.
    - **Concurrency lease tồn đầu (`V2-02`, `V3-05`):** 2 thread gọi `retryForProduct` đồng thời trên `FAILED` (chỉ 1 lấy được `lease_token`); kiểm tra `UPDATE` lỗi muộn với `attempt_version`/`lease_token` cũ cho `affectedRows = 0`; test bảo lưu barcode; test cách ly tenant A/B; test sửa giá cập nhật `version` & `priceUpdatedAt`.
  - `GatewayRoutingRegressionTest` (trong `services/api-gateway`):
    - Xác nhận `/api/products/**` và `/api/categories/**` định tuyến tới `product-service` (không bị cắt prefix).
    - Xác nhận `/api/inventory/status` vẫn trả `200` và `/api/inventory/**` định tuyến đúng (xem `XN-DB-01` & Plan 02 Task 8).
    - Xác nhận `/internal/products/**` không có route trên Gateway (`404`).

- [ ] **Step 2: Chạy tests xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=ProductControllerTest`
Expected: FAIL do chưa có `ProductController` và `InternalProductController`.

- [ ] **Step 3: Implement `ProductController`, `InternalProductController` và cập nhật route trong `services/api-gateway/src/main/resources/application.yaml`**

- [ ] **Step 4: Chạy toàn bộ test suite & verify**

Run: `bash ./mvnw -B verify` (từ `services/product-service` và `services/api-gateway`)
Expected: `BUILD SUCCESS`, toàn bộ unit tests và `MockMvc` tests xanh.
Khi có PostgreSQL local: chạy thêm với `PRODUCT_TEST_JDBC_URL` để xác minh `ProductPostgresIntegrationTest` và chạy `verify_product_002.psql`.

- [ ] **Step 5: Commit** (`feat(product): expose public, export, operation-lookup, and internal APIs with gateway routes`)

---

## Acceptance Criteria & Verification

- [ ] Toàn bộ `FR-PROD01–08` và `P01–P16` đạt unit test + `MockMvc` test + PostgreSQL integration test.
- [ ] Phục hồi khởi tạo tồn ban đầu chạy đúng cho cả `initialQuantity = 0` (Quản lý không cần `inventory.stock_in`) lẫn `initialQuantity > 0` (yêu cầu `inventory.stock_in`) và sau crash giữa hai bước (`F01`, `F02`).
- [ ] Kịch bản chấp nhận `AC-G1`, `AC-P01` đến `AC-P16` trong [00-overview-roadmap.md](00-overview-roadmap.md) đều pass.
- [ ] Kiểm chứng DB tách 4 bước (`F20`): (1) `verify.psql` + `smoke.psql` trên baseline sạch, (2) áp dụng `002_product_spec_extensions.sql` + `verify_product_002.psql`, (3) chạy lại `002` lần 2 không lỗi, (4) chạy `002` trên DB đã có dữ liệu kiểm chứng backfill barcode & SKU sequence.
- [ ] `bash ./mvnw -B verify` xanh trên `services/product-service` và `services/api-gateway` (kèm regression `/api/inventory/status`).
