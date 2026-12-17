# Phase 1 · Inventory Service Core (Backend) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.
> **Trạng thái (Đợt 14A):** *Implemented* & *Verified internally + PostgreSQL 17.10* (`InventoryCorePostgresIntegrationTest` [7] & unit/MockMvc/OpenAPI tests đạt; migration `inventory_db/002–003` + `verify_inventory_002/003` + `smoke_inventory.psql` + rerun đạt). *Pending external integration:* Auth service identity & quyền bù (`XN-AUTH-02`, `XN-AUTH-03`), Gateway bỏ `StripPrefix=2` (`XN-DB-01`), `AppShell` cảnh báo toàn workspace (`XN-FE-ALERTS`).

**Goal:** Triển khai phần lõi của `services/inventory-service` trên nền `inventory_db` baseline Word, đáp ứng `FR-PROD06` (bước kho), `FR-INV01–03`, `FR-INV06`, `FR-INV07` (sổ S & tra cứu thao tác), `K01–K18`, cảnh báo Chủ hộ bền vững (`K08`, sẵn sàng cho `R15`, `R17`, `T11`, `T14`) và hạ tầng Outbox Dispatcher không dùng broker ngoài.

**Architecture:** Tổ chức `services/inventory-service` theo Clean Architecture và `JdbcClient` giống `order-service`; không bật lại Flyway legacy `V1__initial_schema.sql`. Mọi lệnh ghi chạy trong 1 local transaction PostgreSQL khóa `inventory_balances ... FOR UPDATE` theo thứ tự `product_id ASC` (chống deadlock), ghi đồng bộ `inventory_balances`, `stock_vouchers`, `stock_transactions`, `operation_requests`, `inventory_alerts` (cảnh báo nội bộ kho) và `outbox_events` (cho các sự kiện cần đồng bộ liên service ở GĐ 3 & GĐ 4). Xây dựng `OutboxEventDispatcher` dùng PostgreSQL `FOR UPDATE SKIP LOCKED` + Spring `@Scheduled` để xử lý tin cậy sau restart mà không thêm Kafka/Redis.

**Tech Stack:** Java 21, Spring Boot 4.1.1 (`webmvc`, `jdbc`/`data-jpa`, `scheduling`, `validation`, `actuator`), PostgreSQL 16 (`inventory_db`, role `ragpos_inventory_app`), JUnit 5, Mockito, Spring MockMvc.

**Spec:** [`docs/requirements/product-inventory-spec.md`](../requirements/product-inventory-spec.md) (§4, §5 PROD06, §6, §9, §10) · Roadmap: [`00-overview-roadmap.md`](00-overview-roadmap.md).

## Global Constraints

- `S = on_hand_quantity`, `R = reserved_quantity`, `A = available_quantity = S − R` (cột sinh trong DB), luôn `S ≥ R ≥ 0` (`G2`).
- Xác minh `unit_code` và `quantity_scale` từ Product Service trước khi ghi; không làm tròn ngầm; không tin `tenantId` từ FE (`G1`).
- Xác thực các endpoint `/internal/inventory/**` bằng `InternalServiceAuthInterceptor` theo ma trận quyền service-to-service (không tin `X-Source-Service` tự khai).
- Không xóa/sửa bản ghi `stock_transactions` hay `stock_vouchers` đã xác nhận (`G4`); sửa sai đi qua giao dịch bù của Chủ hộ (`K10–K11`).
- Giao dịch bù (`K10–K11`) **chỉ** áp dụng cho dòng `STOCK_IN`/`STOCK_OUT` thủ công gốc — **loại trừ** `is_initial_stock = true`, giao dịch bù khác (`compensates_transaction_id IS NOT NULL`), `SALE_OUT`, `RETURN_IN`, và `ADJUSTMENT`.
- Không sửa baseline `infra/postgres/sql/04_inventory.sql`; bổ sung schema qua `infra/postgres/migrations/inventory_db/002_inventory_vouchers_and_alerts.sql`.
- **Bảo toàn đường dẫn status (`F17`):** `InventoryController` giữ đồng thời `@GetMapping({"/status", "/api/inventory/status"})` để cả container health/legacy và route Gateway (khi bỏ `StripPrefix=2`) đều hoạt động bình thường.
- Giữ hook `ActiveCountLockChecker` (mặc định `NoOp` ở GĐ 1, thay bằng `@Primary` ở Plan 04) để chặn nhập/xuất/bù khi đang kiểm kê.

## Review Focus

1. **Phiếu nhiều dòng lỗi 1 dòng & deadlock khi 2 phiếu ngược thứ tự sản phẩm (`K01–K03`, `G4`):** Phiếu có X và Y, Y thiếu `A` hoặc đang đếm → không ghi X, trả đúng `lineErrors` cho Y kèm `availableQuantity` mới nhất; 2 phiếu đồng thời `(X, Y)` và `(Y, X)` khóa theo `product_id ASC` nên không deadlock (test ở Task 4 & Task 5).
2. **Loại trừ `is_initial_stock = true` khỏi giao dịch bù & giới hạn bù đồng thời (`K10–K11`, `F09`):** Chủ hộ thử bù dòng tồn ban đầu (`is_initial_stock = true`), dòng bù khác, `SALE_OUT`, `RETURN_IN` hoặc `ADJUSTMENT` → bị chặn `400 COMPENSATION_NOT_ALLOWED`; nhân viên kho thử gọi bù → `403`; hai request bù đồng thời trên cùng dòng nhập tay `100` → kiểm soát đồng thời chính xác và chặn khi `A < lượng bù` (test ở Task 6).
3. **Cảnh báo `K08` & phân loại đầy đủ `alert_type` (`K08`, `R15`, `R17`, `T11`, `T14`, `F06`):** `inventory_alerts.alert_type` hỗ trợ đủ 5 loại (`DAMAGE_LOSS_STOCK_OUT`, `RECONCILIATION_OVERDUE`, `LATE_PAYMENT_AFTER_RELEASE`, `RETURN_DAMAGED`, `RETURN_DISCREPANCY`), chống lặp bằng `UNIQUE(tenant_id, alert_type, reference_id)`; phiếu xuất `DAMAGED`/`LOST` lỗi không sinh cảnh báo, retry không sinh bản trùng (test ở Task 5).
4. **Outbox Dispatcher chống gửi trùng & phục hồi sau restart (`F03`):** Sự kiện `PENDING` được claim bằng `FOR UPDATE SKIP LOCKED`, retry backoff khi consumer lỗi tạm thời, đánh dấu `PUBLISHED` khi consumer trả thành công, giữ an toàn sau restart mà không thêm broker ngoài (test ở Task 8).
5. **Xác thực service-to-service & tra cứu thao tác `G3` (`F04`, `F08`):** `order-service` gọi nhầm `/internal/inventory/initial-stock` bị chặn `403`; `product-service` chỉ được gọi `balances/initialize`, `initial-stock` và tra cứu `operations/{type}/{key}` đúng tenant; FE tra cứu `GET /api/inventory/operations/{type}/{key}` sau timeout để biết kết quả trước khi sửa form (test ở Task 1, Task 3 & Task 8).

## Điểm chưa chốt cần xác nhận trước khi thực thi

- `[CẦN CHỐT - XN-AUTH-02]` Quyền giao dịch bù (`K10`): tạm kiểm tra `actor.isOwner()` + quyền kho; chờ Auth xác nhận có tách mã quyền riêng (`inventory.compensate`) không.
- `[CẦN CHỐT - XN-AUTH-03]` Chuẩn xác thực service-to-service gắn định danh service (`InternalServiceAuthInterceptor`).
- `[CẦN CHỐT - XN-DB-01]` Xác nhận bỏ `StripPrefix=2` trên `api-gateway` cho `/api/inventory/**` (kèm giữ `/api/inventory/status` và `/status` trên `InventoryController`).
- `[CẦN CHỐT - XN-DB-03]` Review migration `002_inventory_vouchers_and_alerts.sql`.
- `[ĐÃ CHỐT - XN-DESIGN-01]` Kênh nhận và độ trễ hiển thị cảnh báo Chủ hộ (`K08`, `R15`, `R17`, `T11`, `T14`): lưu bền vững `inventory_alerts` + FE polling mỗi 15 giây khi Chủ hộ online (không tự đánh dấu đã đọc khi tải danh sách, không reload bảng tồn kho). Phối hợp shared layout qua `XN-FE-SHELL`.
- `[ĐÃ CHỐT - XN-DESIGN-02]` **Chính sách bù (`K10–K11`):** Tối đa **1 lần bù thành công** trên mỗi dòng giao dịch gốc (`0 < qty <= |original_delta|`, cho phép bù một phần nhưng sau khi bù thành công không được bù lần thứ 2; bảo vệ ở DB bằng partial unique index `stock_transactions_compensation_uq`).

---

## File Structure

- **Migration & Checks:**
  - Create: `infra/postgres/migrations/inventory_db/002_inventory_vouchers_and_alerts.sql`
  - Create: `infra/postgres/checks/verify_inventory_002.psql`
- **Domain (`com.ragpos.inventory_service.domain.*`):**
  - Create: `domain/model/InventoryException.java` (hỗ trợ `code`, `fieldErrors`, `lineErrors`)
  - Create: `domain/model/StockStatus.java`, `StockInReason.java`, `StockOutReason.java`, `InventoryAlertType.java`
  - Create: `domain/service/InventoryRules.java`
- **Application (`com.ragpos.inventory_service.application.*`):**
  - Create: `application/port/out/ProductCatalogClient.java`, `ActiveCountLockChecker.java`, `BalanceStore.java`, `VoucherStore.java`, `LedgerQueryStore.java`, `AlertStore.java`, `OutboxStore.java`, `OutboxEventPublisher.java`, `OperationLookupStore.java`
  - Create: `application/command/InitializeProductBalance.java` (`FR-PROD06` tồn `0` & tồn dương)
  - Create: `application/command/CreateStockInVoucher.java` (`FR-INV02`, `K01–K05`)
  - Create: `application/command/CreateStockOutVoucher.java` (`FR-INV03`, `K06–K09`)
  - Create: `application/command/CompensateStockTransaction.java` (`K10–K11`, loại trừ `is_initial_stock = true`)
  - Create: `application/command/ManageThreshold.java` (`FR-INV06`, `K15–K17`)
  - Create: `application/command/DispatchOutboxEvents.java` (xử lý `outbox_events` đáng tin cậy)
  - Create: `application/query/QueryInventoryBalances.java` (`FR-INV01`, `K12–K17`)
  - Create: `application/query/QueryStockLedger.java` (`FR-INV07`, `K18`)
  - Create: `application/query/QueryOwnerAlerts.java` (`K08`, dùng chung cho `R15`, `R17`, `T11`, `T14`)
- **Adapters (`com.ragpos.inventory_service.adapter.*`):**
  - Modify: `InventoryController.java` (giữ `@GetMapping({"/status", "/api/inventory/status"})`)
  - Create: `adapter/out/client/AuthProfileClient.java`, `HttpProductCatalogClient.java`
  - Create: `adapter/out/persistence/OperationRequestSupport.java`, `JdbcBalanceStore.java`, `JdbcVoucherStore.java`, `JdbcLedgerQueryStore.java`, `JdbcAlertStore.java`, `JdbcOutboxStore.java`, `NoOpActiveCountLockChecker.java`
  - Create: `adapter/in/scheduler/OutboxRelayScheduler.java` (`@Scheduled` đọc & chuyển `outbox_events`)
  - Create: `adapter/in/web/GlobalExceptionHandler.java`, `ApiErrorResponse.java`, `InternalServiceAuthInterceptor.java`
  - Create: `adapter/in/web/InventoryBalanceController.java`, `StockVoucherController.java`, `StockLedgerController.java`, `InventoryAlertController.java`, `InternalInventoryController.java`
- **Tests (`services/inventory-service/src/test/java/com/ragpos/inventory_service/`):**
  - Create: `domain/service/InventoryRulesTest.java`, `adapter/in/web/InternalServiceAuthInterceptorTest.java`
  - Create: `adapter/out/client/HttpProductCatalogClientTest.java`
  - Create: `application/command/InitializeProductBalanceTest.java`, `CreateStockInVoucherTest.java`, `CreateStockOutVoucherTest.java`, `CompensateStockTransactionTest.java`, `ManageThresholdTest.java`, `DispatchOutboxEventsTest.java`
  - Create: `adapter/in/web/InventoryCoreControllersTest.java`, `InventoryCorePostgresIntegrationTest.java`

---

### Task 1: Migration `002_inventory_vouchers_and_alerts.sql`, Nền tảng Auth/Service & Domain Rules

**Files:**
- Create: `infra/postgres/migrations/inventory_db/002_inventory_vouchers_and_alerts.sql`
- Create: `infra/postgres/checks/verify_inventory_002.psql`
- Modify: `services/inventory-service/src/main/java/com/ragpos/inventory_service/InventoryController.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/domain/model/InventoryException.java`, `StockStatus.java`, `StockInReason.java`, `StockOutReason.java`, `InventoryAlertType.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/domain/service/InventoryRules.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/client/AuthProfileClient.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/web/InternalServiceAuthInterceptor.java`, `ApiErrorResponse.java`, `GlobalExceptionHandler.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/OperationRequestSupport.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/port/out/ActiveCountLockChecker.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/NoOpActiveCountLockChecker.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/domain/service/InventoryRulesTest.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/adapter/in/web/InternalServiceAuthInterceptorTest.java`

**Interfaces:**
- Produces:
  - `ActiveCountLockChecker.findLockedProductIds(UUID tenantId, Collection<UUID> productIds)` -> `Set<UUID>` (override bởi `@Primary` ở Plan 04).
  - `InventoryAlertType`: `DAMAGE_LOSS_STOCK_OUT` (`K08`), `RECONCILIATION_OVERDUE` (`R15`), `LATE_PAYMENT_AFTER_RELEASE` (`R17`), `RETURN_DAMAGED` (`T11`), `RETURN_DISCREPANCY` (`T14`).
  - `ApiErrorResponse(Instant timestamp, int status, String code, String rejectionClass, String message, Map<String, String> fieldErrors, List<LineError> lineErrors)` (`rejectionClass` gồm 5 giá trị tường minh: `DEFINITIVE_BUSINESS_REJECTION`, `IDEMPOTENCY_CONFLICT`, `IN_PROGRESS`, `TRANSIENT_OR_UNCERTAIN`, `AUTH_OR_PERMISSION` phục vụ `V2-01` & `V3-02`; riêng `409 IDEMPOTENCY_CONFLICT` trả class `IDEMPOTENCY_CONFLICT`, còn `409 IDEMPOTENCY_IN_PROGRESS` trả class `IN_PROGRESS`).

- [ ] **Step 1: Viết failing unit tests trong `InventoryRulesTest` và `InternalServiceAuthInterceptorTest`**

**Executable Test Example (`InventoryRulesTest`) + Test Scenarios (`InternalServiceAuthInterceptorTest`, TDD — RED → GREEN):**
```java
@Test
void classifiesFourStockStatusesAndThresholdAlertExactlyAsSpec() {
    assertEquals(StockStatus.OUT_OF_STOCK, InventoryRules.classifyStatus(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.TEN));
    assertEquals(StockStatus.FULLY_RESERVED, InventoryRules.classifyStatus(new BigDecimal("5"), new BigDecimal("5"), new BigDecimal("3")));
    assertTrue(InventoryRules.isUnderThreshold(BigDecimal.ZERO, new BigDecimal("3")));
    assertFalse(InventoryRules.isUnderThreshold(BigDecimal.ZERO, BigDecimal.ZERO));
    assertFalse(InventoryRules.isUnderThreshold(BigDecimal.ZERO, null));
    assertEquals(StockStatus.LOW_STOCK, InventoryRules.classifyStatus(new BigDecimal("10"), new BigDecimal("2"), new BigDecimal("10")));
    assertEquals(StockStatus.NORMAL, InventoryRules.classifyStatus(new BigDecimal("10"), new BigDecimal("2"), new BigDecimal("8")));
}
```
Test scenarios bắt buộc trong `InternalServiceAuthInterceptorTest` (mỗi scenario cài thành `@Test` riêng có assertion cụ thể, không để thân hàm chỉ chứa comment):
1. `allowsProductServiceOnlyOnBalanceInitInitialStockAndInitOperationLookup`: credential gắn `product-service` → `preHandle` trả `true` cho `/internal/inventory/balances/initialize`, `/internal/inventory/initial-stock`, `/internal/inventory/operations/INITIAL_STOCK/{k}`; ném `403 INTERNAL_SERVICE_FORBIDDEN` cho `/internal/inventory/reservations` và `/internal/inventory/operations/RESERVE_ORDER/{k}`.
2. `rejectsOrderServiceOnInitialStockAndSpoofedSourceHeader`: credential gắn `order-service` gửi kèm header giả `X-Source-Service: product-service` gọi `/internal/inventory/initial-stock` → `assertThrows(InventoryException.class)` với `status=403`; thiếu hoặc sai credential → `status=401`.

- [ ] **Step 2: Chạy tests xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=InventoryRulesTest,InternalServiceAuthInterceptorTest` (từ `services/inventory-service`)
Expected: FAIL do chưa có `InventoryRules` và `InternalServiceAuthInterceptor`.

- [ ] **Step 3: Viết `002_inventory_vouchers_and_alerts.sql`, `verify_inventory_002.psql` và implement các class nền tảng**
  - Nội dung `002_inventory_vouchers_and_alerts.sql` (idempotent qua `ragpos_meta.schema_migrations`, bảo toàn mọi dữ liệu baseline đã tồn tại):
    - `stock_vouchers(voucher_id UUID PK, tenant_id UUID NOT NULL, voucher_code VARCHAR(40) NOT NULL, voucher_type VARCHAR(20) CHECK IN ('STOCK_IN','STOCK_OUT'), reason_code VARCHAR(40) NOT NULL, reason_detail TEXT, source_note TEXT, note TEXT, operation_id UUID NOT NULL, actor_user_id UUID NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT now(), UNIQUE(tenant_id, voucher_code), UNIQUE(tenant_id, voucher_id), FK(tenant_id, operation_id) -> operation_requests)`.
    - Mở rộng `stock_transactions`: thêm các cột nullable/default an toàn với dữ liệu cũ: `voucher_id UUID`, `compensates_transaction_id UUID`, `is_initial_stock BOOLEAN NOT NULL DEFAULT false`; FK ghép `(tenant_id, voucher_id) -> stock_vouchers`, `(tenant_id, compensates_transaction_id) -> stock_transactions`; partial unique `stock_transactions_initial_stock_uq ON stock_transactions(tenant_id, product_id) WHERE is_initial_stock = true`; partial unique `stock_transactions_voucher_product_uq ON stock_transactions(tenant_id, voucher_id, product_id) WHERE voucher_id IS NOT NULL`; trigger `BEFORE UPDATE OR DELETE ON stock_transactions` từ chối mọi sửa/xóa (`G4`).
    - Bắt buộc theo `XN-DESIGN-02` (đã chốt): tạo `stock_transactions_compensation_uq ON stock_transactions(tenant_id, compensates_transaction_id) WHERE compensates_transaction_id IS NOT NULL` để bảo đảm mỗi dòng gốc chỉ được bù thành công tối đa 1 lần ở tầng DB.
    - `inventory_threshold_history(history_id UUID PK, tenant_id UUID NOT NULL, product_id UUID NOT NULL, old_minimum NUMERIC(18,3), new_minimum NUMERIC(18,3), actor_user_id UUID NOT NULL, changed_at TIMESTAMPTZ NOT NULL DEFAULT now())`.
    - `inventory_alerts(alert_id UUID PK, tenant_id UUID NOT NULL, alert_type VARCHAR(40) NOT NULL CHECK (alert_type IN ('DAMAGE_LOSS_STOCK_OUT','RECONCILIATION_OVERDUE','LATE_PAYMENT_AFTER_RELEASE','RETURN_DAMAGED','RETURN_DISCREPANCY')), reference_id UUID NOT NULL, title VARCHAR(200) NOT NULL, payload JSONB NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT now(), acknowledged_by UUID, acknowledged_at TIMESTAMPTZ, UNIQUE(tenant_id, alert_type, reference_id))`.
    - `verify_inventory_002.psql` (`V2-04`, `V3-07`): chạy **ngay sau khi áp dụng `002_inventory_vouchers_and_alerts.sql` trên baseline 11 bảng** (trước khi áp dụng các migration Phase 2–4), kiểm tra chính xác **14 bảng `public`** theo tên (11 bảng baseline + `stock_vouchers`, `inventory_threshold_history`, `inventory_alerts`), các cột mới trên `stock_transactions`, 5 giá trị `alert_type`, partial unique indexes, trigger bất biến và bản ghi `002_inventory_vouchers_and_alerts` trong `ragpos_meta.schema_migrations`.
    - Cập nhật `InventoryController` hỗ trợ `@GetMapping({"/status", "/api/inventory/status"})`.

- [ ] **Step 4: Chạy tests xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=InventoryRulesTest,InternalServiceAuthInterceptorTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(inventory): add migration 002, service auth matrix, domain rules, and status compatibility`)

---

### Task 2: Product Catalog Client Adapter (`ProductCatalogClient`)

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/port/out/ProductCatalogClient.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/client/HttpProductCatalogClient.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/adapter/out/client/HttpProductCatalogClientTest.java`

**Interfaces:**
- Consumes: Product Service internal endpoints (`/internal/products/{productId}`, `/internal/products/batch-lookup`, `/internal/products/lookup`) kèm credential của `inventory-service`.
- Produces:
  - `ProductSnapshot(UUID productId, String sku, String barcode, String productName, String unitCode, int quantityScale, BigDecimal sellingPrice, String currency, String status, long version, Instant priceUpdatedAt)` (bao gồm `sellingPrice`, `version`, `priceUpdatedAt` để tái dùng ở Plan 06 chốt giá `P15`; Inventory không sở hữu hay lưu đè giá bán).
  - `ProductCatalogClient.findByIds(UUID tenantId, Collection<UUID> productIds)` -> `Map<UUID, ProductSnapshot>`
  - `ProductCatalogClient.findByBarcode(UUID tenantId, String barcode)` -> `Optional<ProductSnapshot>`
  - `ProductCatalogClient.searchForInventory(UUID tenantId, String query, boolean includeDiscontinued)` -> `List<ProductSnapshot>`

- [ ] **Step 1: Viết failing test `HttpProductCatalogClientTest`**

**Test Scenarios (TDD — RED → GREEN):**
1. `HttpProductCatalogClientTest.mapsLiveProductSnapshotAndSendsInventoryCredential`:
   - *Precondition:* Local stub HTTP server kiểm tra credential của `inventory-service` và `tenantId`, trả `200` JSON gồm `unitCode="kg", quantityScale=3, sellingPrice=25000, status="ACTIVE", version=2, priceUpdatedAt`.
   - *Action & Assertions:* `findByIds(tenant, List.of(p1))` → `assertEquals(3, snapshot.quantityScale())`, `assertEquals(new BigDecimal("25000"), snapshot.sellingPrice())`, `assertEquals(2L, snapshot.version())`.
2. `HttpProductCatalogClientTest.failsClosedWhenProductServiceReturns503OrTimesOut`:
   - *Action & Assertions:* Stub trả `503` hoặc vượt `readTimeout` → `assertThrows(InventoryException.class)` với `status=503, code="PRODUCT_SERVICE_UNAVAILABLE", rejectionClass="TRANSIENT_OR_UNCERTAIN"` (tuyệt đối không tự đoán đơn vị/scale).
   - *RED:* Fail do chưa có `HttpProductCatalogClient`.

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=HttpProductCatalogClientTest`
Expected: FAIL.

- [ ] **Step 3: Implement `ProductCatalogClient` và `HttpProductCatalogClient`** (timeout ngắn: connect 2s, read 3s).

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=HttpProductCatalogClientTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(inventory): add authenticated Product Service client adapter`)

---

### Task 3: Khởi tạo Số dư (`FR-PROD06` — `0` & Dương) & Tra cứu Tồn kho (`FR-INV01`, `K12–K17`)

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/port/out/BalanceStore.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/InitializeProductBalance.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/query/QueryInventoryBalances.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcBalanceStore.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/web/InternalInventoryController.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/web/InventoryBalanceController.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/InitializeProductBalanceTest.java`

**Interfaces:**
- Consumes: `ProductCatalogClient`, `OperationRequestSupport`.
- Produces:
  - Internal `POST /internal/inventory/balances/initialize` (chỉ `product-service`) — khởi tạo dòng `inventory_balances(S=0, R=0)` idempotent (`ON CONFLICT DO NOTHING`, không ghi đè số dư đã có, ghi `operation_requests(INIT_ZERO_BALANCE)` để hỗ trợ tra cứu phục hồi `F01`/`F02`).
  - Internal `POST /internal/inventory/initial-stock` (chỉ `product-service`) — tạo phiếu `STOCK_IN` với `reasonCode = INITIAL_STOCK` ("Tồn ban đầu"), `is_initial_stock = true`; chặn `409 INITIAL_STOCK_ALREADY_RECORDED` nếu đã từng nhập tồn đầu kể cả đổi khóa (`FR-PROD06`).
  - Internal `GET /internal/inventory/operations/{operationType}/{requestKey}?tenantId=...` — **trong Phase 1 chỉ hỗ trợ caller `product-service` cho đúng 2 loại `INIT_ZERO_BALANCE` và `INITIAL_STOCK`** (`V2-05`, `V3-03`); mọi caller hoặc `operationType` khác bị chặn `403` (Plan 06 Task 1 & Task 5 mới mở rộng thêm quyền tra `RESERVE_ORDER`, `RELEASE_RESERVATION`, `ISSUE_ORDER` riêng cho `order-service`). Ngoài ra, khi `POST /internal/inventory/initial-stock` trả `409 INITIAL_STOCK_ALREADY_RECORDED`, response trả kèm `existingVoucherId` (hoặc tra qua `GET /internal/inventory/balances/{productId}?tenantId=...` nội bộ cho `product-service`) để Product đối chiếu dứt điểm trường hợp thành công đến muộn (`V3-05`).
  - Public `GET /api/inventory/balances` (`inventory.read`) — lọc `q`, `underThreshold`, `includeZeroDiscontinued`, `page`, `size`; trả `items[]` kèm `fetchedAt` (`K13`), `balanceInitialized` (phân biệt rõ sản phẩm chưa có dòng `inventory_balances` với `S = 0` đã xác nhận — `F01`), `onHandQuantity`, `reservedQuantity`, `availableQuantity`, `minimumQuantity`, `stockStatus`, `isUnderThreshold`.
  - Public `GET /api/inventory/balances/{productId}` (`inventory.read`) & `GET /api/inventory/scan?barcode=...` (`inventory.read`, `K14`).

- [ ] **Step 1: Viết failing tests trong `InitializeProductBalanceTest`**

**Executable Test Example + Test Scenario (TDD — RED → GREEN):**
```java
@Test
void positiveInitialStockRecordsOnceReplaysSameKeyAndBlocksSecondKey() {
    var r1 = service.recordInitialStock(tenant, ownerId, productId, new BigDecimal("5"), "stock-key-1");
    assertEquals(new BigDecimal("5"), r1.onHandAfter());
    var replay = service.recordInitialStock(tenant, ownerId, productId, new BigDecimal("5"), "stock-key-1");
    assertEquals(r1.voucherId(), replay.voucherId());
    var exDup = assertThrows(InventoryException.class,
            () -> service.recordInitialStock(tenant, ownerId, productId, new BigDecimal("5"), "stock-key-2"));
    assertEquals("INITIAL_STOCK_ALREADY_RECORDED", exDup.code());
    var exScale = assertThrows(InventoryException.class,
            () -> service.recordInitialStock(tenant, ownerId, chaiProductId, new BigDecimal("1.25"), "stock-key-3"));
    assertEquals("INVALID_QUANTITY_SCALE", exScale.code());
}
```
Scenario bổ sung (`zeroBalanceInitIsIdempotentAndDoesNotOverwriteExistingStock`): sản phẩm đã có `S=5` → gọi `initializeZero(tenant, productId, "init0:" + productId)` → `assertEquals(new BigDecimal("5"), balance.onHand())`, `assertEquals(0, ledgerCount)`, `operation_requests` lưu `SUCCEEDED`. Scenario bổ sung (`internalOperationLookupRestrictsProductServiceToInitTypes` — `V2-05`): `product-service` tra `INITIAL_STOCK` đúng tenant → `200`; tra `STOCK_OUT` hoặc `RESERVE_ORDER` → `403`.

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=InitializeProductBalanceTest`
Expected: FAIL.

- [ ] **Step 3: Implement `InitializeProductBalance`, `QueryInventoryBalances`, `JdbcBalanceStore`, `InternalInventoryController`, `InventoryBalanceController`**
  - Ghép Product và Balance theo `(tenant_id, product_id)`. Sản phẩm `ACTIVE` từ Product Service nhưng chưa có dòng `inventory_balances` trả `balanceInitialized = false`, `onHandQuantity = null` (không bịa `0`).
  - Mặc định `includeZeroDiscontinued = false`: hiện `ACTIVE` + `DISCONTINUED` có `S > 0`; khi có `q` hoặc `includeZeroDiscontinued = true` thì hiện cả `DISCONTINUED` có `S = 0` (`K12`).

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=InitializeProductBalanceTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(inventory): implement zero/positive balance init, operation lookup, and stock query`)

---

### Task 4: Phiếu Nhập kho Thủ công Nhiều dòng (`FR-INV02`, `K01–K05`)

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/port/out/VoucherStore.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/CreateStockInVoucher.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcVoucherStore.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/CreateStockInVoucherTest.java`

**Interfaces:**
- Consumes: `ProductCatalogClient`, `ActiveCountLockChecker`, `OperationRequestSupport`.
- Produces:
  - `CreateStockInVoucher.execute(Command cmd)` -> `VoucherResult(UUID voucherId, String voucherCode, Instant occurredAt, List<VoucherLineResult> lines)`.

- [ ] **Step 1: Viết failing tests trong `CreateStockInVoucherTest`**

**Test Scenarios (TDD — RED → GREEN, mỗi scenario cài thành `@Test` riêng với assertion cụ thể):**
1. `rejectsEmptyVoucherDuplicateProductMissingOtherDetailAndLockedProductAtomically`:
   - *Action & Assertions:* (a) 0 dòng → `assertThrows(400, "EMPTY_VOUCHER", DEFINITIVE_BUSINESS_REJECTION)`; (b) 2 dòng trùng `productId` → `assertThrows(400, "DUPLICATE_PRODUCT_LINE")`; (c) `reason=OTHER` mô tả trắng → `assertThrows(400, "REASON_DETAIL_REQUIRED")`; (d) `[X hợp lệ, Y đang khóa kiểm kê]` → `assertThrows(409)` với `lineErrors` chỉ chứa Y (`PRODUCT_UNDER_COUNT`) và `X` không thay đổi `S`.
2. `recordsMultiLineStockInIncludingDiscontinuedAndReplaysIdempotently`:
   - *Precondition:* Sản phẩm ngừng bán X có `S=10, R=3`.
   - *Action & Assertions:* Nhập `+5` với `key="in-1"` → `assertEquals(15, onHandAfter)`, `assertEquals(3, reservedAfter)`, `assertEquals(12, availableAfter)`, ghi 1 `stock_vouchers` + 1 `stock_transactions(STOCK_IN)`; gửi lại cùng `key="in-1"` và cùng payload → `assertEquals(first.voucherId(), replay.voucherId())`, `S` vẫn `15`; gửi lại `key="in-1"` với lượng `+6` → `assertThrows(409, "IDEMPOTENCY_CONFLICT")` với **`rejectionClass == "IDEMPOTENCY_CONFLICT"`** (`V3-02`, không trả `DEFINITIVE_BUSINESS_REJECTION` và không tạo phiếu thứ hai).
   - *RED:* Fail assertion nghiệp vụ trước khi implement `CreateStockInVoucher`.

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=CreateStockInVoucherTest`
Expected: FAIL.

- [ ] **Step 3: Implement `CreateStockInVoucher` và `JdbcVoucherStore.recordStockIn(...)`**
  - Sắp xếp `productId ASC` trước khi khóa `inventory_balances ... FOR UPDATE`; chỉ cho phép lý do `NEW_STOCK`, `RESTOCK`, `GIFT_RECEIVED`, `OTHER` (cấm client gửi `INITIAL_STOCK`).

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=CreateStockInVoucherTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(inventory): implement multi-line manual stock-in voucher`)

---

### Task 5: Phiếu Xuất kho Thủ công Nhiều dòng & Cảnh báo Chủ hộ `K08` (`FR-INV03`, `K06–K09`)

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/CreateStockOutVoucher.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/port/out/AlertStore.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcAlertStore.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/web/StockVoucherController.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/web/InventoryAlertController.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/CreateStockOutVoucherTest.java`

**Interfaces:**
- Consumes: `ProductCatalogClient`, `ActiveCountLockChecker`, `VoucherStore`, `AlertStore`.
- Produces:
  - `POST /api/inventory/vouchers/stock-in` (`inventory.stock_in`, `Idempotency-Key`, `operation_type = STOCK_IN`)
  - `POST /api/inventory/vouchers/stock-out` (`inventory.stock_out`, `Idempotency-Key`, `operation_type = STOCK_OUT`)
  - `GET /api/inventory/alerts?unacknowledgedOnly=...` (`OWNER`) & `POST /api/inventory/alerts/{alertId}/acknowledge` (`OWNER`) — trung tâm cảnh báo bền vững phục vụ `K08`, `R15`, `R17`, `T11`, `T14`. *Ngoại lệ `G3` có căn cứ (`V3-03`):* thao tác xác nhận đã xem chỉ cập nhật `acknowledged_at = COALESCE(acknowledged_at, now())` trên `inventory_alerts`, không tạo dòng lịch sử hay đổi tồn kho nên **tự nhiên idempotent** và không cần `operation_requests`.

- [ ] **Step 1: Viết failing tests trong `CreateStockOutVoucherTest`**

**Test Scenarios (TDD — RED → GREEN):**
1. `rejectsExceedingLiveAvailableStockWithoutCreatingAlert`:
   - *Precondition:* `S=8, R=3 (A=5)`.
   - *Action & Assertions:* Xuất `6` lý do `DAMAGED` → `assertThrows(409, "INSUFFICIENT_AVAILABLE_STOCK")` với `lineErrors[0].availableQuantity == 5`, `S` vẫn `8`, `R` vẫn `3`, `0` bản ghi `inventory_alerts`.
2. `recordsStockOutAndCreatesSingleDedupedOwnerAlertOnlyForDamageOrLoss`:
   - *Precondition:* `S=8, R=3 (A=5)`.
   - *Action & Assertions:* Xuất `5` lý do `DAMAGED` với `key="out-1"` → `assertEquals(3, onHandAfter)`, `assertEquals(3, reservedAfter)`, `assertEquals(0, availableAfter)`, tạo đúng 1 `inventory_alerts(DAMAGE_LOSS_STOCK_OUT, voucherId)`; retry `key="out-1"` → trả cùng `voucherId`, số alert vẫn `1`; phiếu xuất lý do `INTERNAL_USE` → thành công và tạo `0` alert.
   - *RED:* Fail do chưa có `CreateStockOutVoucher`.

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=CreateStockOutVoucherTest`
Expected: FAIL.

- [ ] **Step 3: Implement `CreateStockOutVoucher`, `JdbcAlertStore`, `StockVoucherController`, `InventoryAlertController`**
  - `DAMAGED` và `LOST` ghi `inventory_alerts(DAMAGE_LOSS_STOCK_OUT, voucher_id)` trong cùng transaction (`ON CONFLICT (tenant_id, alert_type, reference_id) DO NOTHING`); không ghi `outbox_events` nếu chưa bật kênh gửi ngoài (`F03`: phân biệt rõ cảnh báo nội bộ với sự kiện đồng bộ liên service).

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=CreateStockOutVoucherTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(inventory): implement manual stock-out voucher and owner K08 alerts`)

---

### Task 6: Giao dịch Bù Sai sót Chủ hộ (`K10–K11`, loại trừ `is_initial_stock`)

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/CompensateStockTransaction.java`
- Modify: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcVoucherStore.java`
- Modify: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/web/StockVoucherController.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/CompensateStockTransactionTest.java`

**Interfaces:**
- Produces:
  - `POST /api/inventory/transactions/{transactionId}/compensate` (`OWNER` + `XN-AUTH-02`, `Idempotency-Key`) -> `CompensationResult(UUID transactionId, UUID originalTransactionId, UUID productId, BigDecimal quantityDelta, BigDecimal onHandBefore, BigDecimal onHandAfter, BigDecimal reservedAfter)`.

- [ ] **Step 1: Viết failing tests trong `CompensateStockTransactionTest`**

**Test Scenarios (TDD — RED → GREEN):**
1. `rejectsNonOwnerInitialStockSystemMovementsAndLockedProduct`:
   - *Action & Assertions:* (a) `WAREHOUSE_STAFF` gọi bù → `assertThrows(403)`; (b) dòng gốc có `isInitialStock=true` (`F09`) → `assertThrows(400, "COMPENSATION_NOT_ALLOWED")`; (c) dòng gốc là `SALE_OUT` / `RETURN_IN` / `ADJUSTMENT` / dòng bù khác → `assertThrows(400, "COMPENSATION_NOT_ALLOWED")`; (d) sản phẩm đang kiểm kê → `assertThrows(409, "PRODUCT_UNDER_COUNT")`.
2. `compensatesManualStockInRespectingAvailableStockOriginalDeltaAndIdempotency`:
   - *Precondition:* Dòng gốc `STOCK_IN +100` (`isInitialStock=false`), tồn hiện tại `S=100, R=10 (A=90)`.
   - *Action & Assertions:* (a) Bù `95` → `assertThrows(409, "INSUFFICIENT_AVAILABLE_STOCK")` với `available=90`; (b) bù `101` → `assertThrows(400, "EXCEEDS_ORIGINAL_QUANTITY")`; (c) bù `90` với `key="comp-1"` → ghi `STOCK_OUT −90` với `compensates_transaction_id=originalId`, `S=10, R=10, A=0`, dòng gốc không đổi; (d) retry `key="comp-1"` trả cùng `transactionId`; (e) bù lần 2 với `key="comp-2"` vượt phần còn lại (hoặc bị chặn theo ĐX A của `XN-DESIGN-02`) → `assertThrows(409)`.
   - *RED:* Fail do chưa có `CompensateStockTransaction`.

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=CompensateStockTransactionTest`
Expected: FAIL.

- [ ] **Step 3: Implement `CompensateStockTransaction` và SQL khóa dòng giao dịch gốc + `inventory_balances FOR UPDATE`**
  - Kiểm tra rõ `original.isInitialStock() == false`, `original.compensatesTransactionId() == null`, `original.movementType() IN (STOCK_IN, STOCK_OUT)`.
  - Chính sách 1 lần bù vs nhiều đợt (`XN-DESIGN-02`) đọc từ `CompensationPolicy` (mặc định đề xuất 1 lần khi chờ chốt, tách gọn thành 1 điều kiện rõ ràng).

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=CompensateStockTransactionTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(inventory): implement owner compensation excluding initial stock and system movements`)

---

### Task 7: Quản lý Ngưỡng Tồn tối thiểu (`FR-INV06`, `K15–K17`)

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/ManageThreshold.java`
- Modify: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/web/InventoryBalanceController.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/ManageThresholdTest.java`

**Interfaces:**
- Consumes: `OperationRequestSupport`.
- Produces:
  - `PUT /api/inventory/balances/{productId}/threshold` (`OWNER` + `inventory.threshold.manage`, header `Idempotency-Key`, `operation_type = UPDATE_THRESHOLD` — áp dụng `G3` vì có ghi lịch sử `inventory_threshold_history` nên cần chống ghi trùng lịch sử và hỗ trợ tra cứu sau timeout theo `V3-03`) với body `{ "minimumQuantity": 10 | 0 | null }` -> trả `BalanceView` mới nhất (không đổi `S`/`R`, ghi `inventory_threshold_history`).

- [ ] **Step 1: Viết failing tests trong `ManageThresholdTest`**

**Test Scenarios (TDD — RED → GREEN):**
1. `rejectsNonOwnerMissingPermissionNegativeOrInvalidScale`:
   - *Action & Assertions:* `WAREHOUSE_STAFF` hoặc `MANAGER` gọi → `assertThrows(403)`; `minimumQuantity = -1` hoặc `1.5` cho sản phẩm `chai (scale=0)` → `assertThrows(400)`.
2. `setsUpdatesAndClearsThresholdRecordingHistoryIdempotentlyWithoutChangingBalances` (`V3-03`):
   - *Precondition:* Sản phẩm có `S=20, R=6, minimum=null`.
   - *Action & Assertions:* Đặt `10` (`key="th-1"`) → retry cùng `key="th-1"` với cùng payload `10` trả kết quả cũ và **không** tạo dòng thứ 2 trong `inventory_threshold_history`; gửi `key="th-1"` với payload `15` → `assertThrows(409, "IDEMPOTENCY_CONFLICT")` (`rejectionClass = "IDEMPOTENCY_CONFLICT"`); đổi `0` (`key="th-2"`) → bỏ `null` (`key="th-3"`): kiểm tra `minimum_quantity` đúng từng bước, `inventory_threshold_history` ghi đúng 3 bản ghi kèm `actor_user_id`, `S` vẫn `20` và `R` vẫn `6`.
   - *RED:* Fail assertion nghiệp vụ trước khi implement `ManageThreshold`.

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=ManageThresholdTest`
Expected: FAIL.

- [ ] **Step 3: Implement `ManageThreshold` và endpoint PUT threshold**

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=ManageThresholdTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(inventory): implement owner per-product threshold management`)

---

### Task 8: Lịch sử Sổ kho S (`FR-INV07`, `K18`), Outbox Dispatcher (`F03`), Operation Lookup (`F08`) & Postgres Tests

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/port/out/LedgerQueryStore.java`, `OutboxStore.java`, `OutboxEventPublisher.java`, `OperationLookupStore.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/query/QueryStockLedger.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/DispatchOutboxEvents.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcLedgerQueryStore.java`, `JdbcOutboxStore.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/scheduler/OutboxRelayScheduler.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/web/StockLedgerController.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/DispatchOutboxEventsTest.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/adapter/in/web/InventoryCoreControllersTest.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/InventoryCorePostgresIntegrationTest.java`

**Interfaces:**
- Produces:
  - `GET /api/inventory/ledger/stock` (`inventory.history.read`) — lọc `from`, `to` (chặn `from > to` bằng `400`), `productId`, `movementType`, `actorUserId`, `voucherCode`, `orderId`, `page`, `size`; trả toàn hộ (cả đồng nghiệp và service theo `K18`), kèm cờ `isInitialStock` và `canCompensate`.
  - `GET /api/inventory/ledger/stock/{transactionId}` (`inventory.history.read`) — chi tiết + liên kết 2 chiều `compensatesTransactionId` / `compensatedByTransactionIds`.
  - `GET /api/inventory/operations/{operationType}/{requestKey}` — tra trạng thái lệnh theo `G3` sau timeout (`V2-01`, `V2-05`, `V3-03`). Áp dụng nghiêm ngặt **bảng `operation_type` chuẩn tại §1.6 của [00-overview-roadmap.md](00-overview-roadmap.md)** và đối chiếu phạm vi actor trên cột `operation_requests.actor_user_id` (không coi việc biết `requestKey` là đủ quyền):
    - `STOCK_IN`: quyền `inventory.stock_in`; `OWNER` xem toàn hộ, nhân viên chỉ xem `actor_user_id = currentUser`; trả tối thiểu `{ operationType, requestKey, status, resourceId, resourceCode, errorCode, rejectionClass, errorMessage, updatedAt }`.
    - `STOCK_OUT`: quyền `inventory.stock_out`; `OWNER` xem toàn hộ, nhân viên chỉ xem `actor_user_id = currentUser`.
    - `COMPENSATE_STOCK`: chỉ `OWNER` (+ `XN-AUTH-02`); xem toàn hộ.
    - `UPDATE_THRESHOLD` (`V3-03`): `OWNER` + `inventory.threshold.manage`; xem toàn hộ.
    - `OPEN_COUNT_SESSION`, `EXTEND_COUNT_SESSION`, `CANCEL_COUNT_SESSION`, `SUBMIT_COUNT` (Phase 2): quyền `inventory.count` (riêng `CANCEL_COUNT_SESSION` cho thêm `OWNER`); **áp dụng `SC17`** (`OWNER` xem toàn hộ, nhân viên chỉ xem `actor_user_id = currentUser`, tuyệt đối không trả `cutoff_on_hand` cho phiên `OPEN`).
    - `APPROVE_ADJUSTMENT`, `REJECT_ADJUSTMENT` (Phase 2): `OWNER` + `inventory.adjust.approve`.
    - `WITHDRAW_ADJUSTMENT` (Phase 2): `inventory.count` + `SC17` (`OWNER` xem toàn hộ, nhân viên chỉ xem `actor_user_id = currentUser`).
    - `RECHECK_RESERVATION` (Phase 3): `OWNER` (+ `XN-AUTH-02`).
    - `CONFIRM_RETURN_RECEIPT`, `REPORT_RETURN_DISCREPANCY` (Phase 4): quyền `inventory.return.receive` (riêng `REPORT_RETURN_DISCREPANCY` cho thêm `OWNER`); `OWNER` xem toàn hộ, nhân viên chỉ xem `actor_user_id = currentUser`.
    - Các lệnh nội bộ (`INIT_ZERO_BALANCE`, `INITIAL_STOCK`, `RESERVE_ORDER`, `RELEASE_RESERVATION`, `ISSUE_ORDER`) bị **từ chối `403`** trên public API này.
    - Khi không tìm thấy khóa trong DB, trả `200 { status: "NOT_FOUND" }` — **tuyệt đối không** trả cờ cho phép FE mở khóa tạo key mới (`V2-01`).
  - `OutboxEventPublisher` (registry theo `event_type`, gắn các handler thật ở Plan 06 `RESERVATION_EXPIRED` và Plan 07 `RETURN_RECEIPT_CONFIRMED` / `RETURN_DISCREPANCY_REPORTED`) + `OutboxRelayScheduler` (`@Scheduled(fixedDelayString = "${inventory.outbox.poll-ms:10000}")`, claim batch bằng `SELECT ... FOR UPDATE SKIP LOCKED`, exponential backoff 15s → 30s → 60s → max 5m, đánh dấu `PUBLISHED` khi consumer trả 2xx/idempotent).

- [ ] **Step 1: Viết failing tests trong `DispatchOutboxEventsTest`, `InventoryCoreControllersTest` và `InventoryCorePostgresIntegrationTest`**

**Test Scenarios (TDD — RED → GREEN):**
1. `DispatchOutboxEventsTest.publishesPendingRetriesTransientWithBackoffAndRecoversAfterRestart`:
   - *Action & Assertions:* (a) Event `PENDING` có publisher trả thành công → `status="PUBLISHED", published_at != null`; (b) publisher ném `503` → giữ `PENDING`, `attempt_count = 1`, `next_attempt_at > now`; (c) chạy lại sau restart khi đến hạn → gửi lại đúng `event_id` ban đầu để consumer dedup rồi chuyển `PUBLISHED`.
2. `InventoryCoreControllersTest.enforcesOperationLookupAuthorizationMatrixAndIdempotencyConflict` (`V2-05`, `V3-02`, `V3-03`):
   - *Negative tests bắt buộc:* (a) Cross-tenant `ownerB` tra khóa của `tenantA` → `404`; (b) Nhân viên A tra khóa `STOCK_OUT` hoặc `SUBMIT_COUNT` có `actor_user_id` của Nhân viên B cùng hộ (`SC17`) → `403`/`404`; (c) User bị thu hồi `inventory.stock_in` tra lại khóa `STOCK_IN` cũ của chính mình → `403`; (d) Nhân viên kho tra `operationType=COMPENSATE_STOCK`, `UPDATE_THRESHOLD` hoặc `RESERVE_ORDER` trên public API → `403`; (e) `operationType` sai tên cũ như `COMPENSATE` hoặc `UNKNOWN` → `400`; (f) Replay `STOCK_IN` cùng khóa nhưng payload khác khi bản ghi gốc đang `PROCESSING`, đã `SUCCEEDED` hoặc đã `FAILED` → đều trả `409` với `code="IDEMPOTENCY_CONFLICT"` và **`rejectionClass="IDEMPOTENCY_CONFLICT"`** (không lộ payload của actor khác nếu khóa thuộc actor khác).
3. `InventoryCorePostgresIntegrationTest` (`@EnabledIfEnvironmentVariable(named = "INVENTORY_TEST_JDBC_URL", matches = ".+")`):
   - **Test DB đúng trình tự Phase 1 (`F20`, `V2-04`, `V3-07`):** chỉ áp dụng tới `002` trên DB sạch (baseline 11 bảng → `verify.psql` → áp dụng `002` → `verify_inventory_002.psql` kiểm tra đúng 14 bảng), chạy `002` trên DB đã có `inventory_balances`/`stock_transactions` baseline, chạy lại `002` lần 2 không lỗi.
   - **Test V2-01 & V3-02 (Transaction A chưa commit, lookup trả `NOT_FOUND`, replay tuần tự hóa qua unique index):** Thread 1 mở transaction `STOCK_IN` với `key="k-race"` nhưng chưa commit (chặn tại `CountDownLatch`); Thread 2 gọi lookup `k-race` thấy `NOT_FOUND` (chưa thấy bản ghi uncommitted); Thread 3 gọi replay `POST /vouchers/stock-in` với đúng `key="k-race"` và payload gốc → bị block trên unique index của `operation_requests` đến khi Thread 1 commit → Thread 3 trả đúng `voucherId` của Thread 1, DB chỉ có **đúng 1 phiếu và 1 biến động tồn**; Thread 4 gửi `key="k-race"` với payload khác → trả `409 IDEMPOTENCY_CONFLICT` (`rejectionClass="IDEMPOTENCY_CONFLICT"`), DB vẫn chỉ có 1 phiếu!
   - **Test concurrency & immutability:** lỗi ghi lịch sử rollback giữ nguyên `S`/`R`; 2 thread nhập/xuất ngược thứ tự `(X,Y)` và `(Y,X)` không deadlock; 2 thread bù cùng dòng gốc; trigger chặn `UPDATE`/`DELETE` trên `stock_transactions`.

- [ ] **Step 2: Chạy tests xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=DispatchOutboxEventsTest,InventoryCoreControllersTest`
Expected: FAIL.

- [ ] **Step 3: Implement `QueryStockLedger`, `DispatchOutboxEvents`, `JdbcLedgerQueryStore`, `JdbcOutboxStore`, `OutboxRelayScheduler`, `StockLedgerController`**

- [ ] **Step 4: Chạy toàn bộ test suite & verify**

Run: `bash ./mvnw -B verify` (từ `services/inventory-service`)
Expected: `BUILD SUCCESS`, toàn bộ unit tests và `MockMvc` tests xanh (cả `InventoryServiceApplicationTests`).
Khi có PostgreSQL local: chạy thêm với `INVENTORY_TEST_JDBC_URL` và `verify_inventory_002.psql`.

- [ ] **Step 5: Commit** (`feat(inventory): implement stock ledger, operation lookup, outbox dispatcher, and core integration tests`)

---

## Acceptance Criteria & Verification

- [ ] `FR-PROD06` (bước kho), `FR-INV01–03`, `FR-INV06`, `FR-INV07` (sổ S), `K01–K18` và Outbox Dispatcher (`F03`) đều có test tự động.
- [ ] Giao dịch bù loại trừ rõ `is_initial_stock = true` (`F09`); `inventory_alerts` đủ 5 loại (`F06`); `GET /status` và `GET /api/inventory/status` cùng hoạt động (`F17`).
- [ ] Kịch bản chấp nhận `AC-G1..G4`, `AC-K01..K18` trong [00-overview-roadmap.md](00-overview-roadmap.md) đều pass.
- [ ] Kiểm chứng DB tách 4 bước (`F20`): (1) baseline `verify.psql` + `smoke.psql`, (2) áp dụng `002` + `verify_inventory_002.psql` + `smoke_inventory.psql`, (3) chạy lại `002` lần 2, (4) chạy `002` trên DB đã có dữ liệu.
- [ ] `bash ./mvnw -B verify` xanh tại `services/inventory-service`.
