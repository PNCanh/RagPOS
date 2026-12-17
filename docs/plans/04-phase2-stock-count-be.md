# Phase 2 · Stock Count & Adjustment (Backend) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.
> **Trạng thái (Đợt 14A):** *Implemented* & *Verified internally + PostgreSQL 17.10* (`inventory-service` `62/62` pass, 0 skipped gồm `StockCountPostgresIntegrationTest` [15] với rollback failure-injection & `serverNow` sync; migration `002–004` + legacy `FAIL_ON_SHARED`/`REMAP` + `verify_inventory_004` + `smoke_inventory_post_004` + rerun đạt; `XN-DB-04` Phương án A). *Pending external integration:* Auth `has-other-approver` (`XN-AUTH-05`), Order POS `count-status` (`XN-ORDER-05`), Return `T14` (Plan 07).

**Goal:** Triển khai đầy đủ vòng đời phiên kiểm kê (`FR-INV04`), xử lý chênh lệch (`FR-INV05`), lịch sử kiểm kê phân quyền, hook liên kết sự cố trả hàng `T14` và API trạng thái kiểm kê cho POS trong `services/inventory-service`, phủ toàn bộ 25 quyết định nghiệp vụ kiểm kê (13/12/2026).

**Architecture:** Mở rộng `inventory_db` bằng migration `004_stock_count_sessions.sql` (tiếp sau `003_inventory_alerts_shared_schema.sql`; mặc định `FAIL_ON_SHARED`, chỉ `REMAP` khi cấu hình tường minh `SET ragpos.migration_004_legacy_mode = 'REMAP'` trước khi gắn FK ghép 3 cột và cập nhật CHECK `WITHDRAWN` trên `stock_adjustment_requests`). Thay `NoOpActiveCountLockChecker` ở Plan 02 bằng `JdbcActiveCountLockChecker` (`@Primary`). **Ranh giới transaction (`F13`):** các thao tác có thể vừa cập nhật trạng thái `EXPIRED` vừa trả lỗi `409` (gia hạn muộn, gửi muộn) dùng mô hình sealed outcome trả về từ method `@Transactional` (commit xong `EXPIRED` rồi tầng service/controller mới ánh xạ thành `409`), tuyệt đối không ném `RuntimeException` bên trong `@Transactional` làm rollback mất `EXPIRED`. Dùng hook `ReturnIncidentLinkPort` (`FailClosedReturnIncidentLinkPort` ở GĐ 2, cài đặt thật ở Plan 07) để liên kết 2 chiều sự cố `T14` ↔ kiểm kê.

**Tech Stack:** Java 21, Spring Boot 4.1.1 (`webmvc`, `jdbc`, `scheduling`, `validation`), PostgreSQL 16 (`inventory_db`), JUnit 5, Mockito, Spring MockMvc.

**Spec:** [`docs/requirements/product-inventory-spec.md`](../requirements/product-inventory-spec.md) (§4, §6 Phiên đếm và điều chỉnh, §7 Inventory→POS, §9) · Phụ thuộc: Plan 02.

## Global Constraints

- Một phiên kiểm kê chỉ cho **1 sản phẩm**; mỗi người tối đa **1 phiên `OPEN`**, mỗi sản phẩm trong hộ tối đa **1 phiên `OPEN`** (`SC01`, `SC10`, `SC11`).
- Hạn ban đầu `opened_at + 15 phút`; gia hạn tối đa **2 lần**, mỗi lần `+10 phút` vào `expires_at` hiện tại (tối đa **35 phút** từ `opened_at`); retry gia hạn cùng `Idempotency-Key` không tiêu thêm lượt (`SC02`, `SC07`, `F14`).
- Chặn mở phiên khi sản phẩm có reservation `ACTIVE` (kể cả `requires_reconciliation = true`), phiên `OPEN` khác, hoặc yêu cầu điều chỉnh `PENDING` (`SC01`, `SC04`).
- Duyệt chỉ cho `OWNER` có `inventory.adjust.approve` và `decided_by <> requested_by`; cộng `Δ` vào **`S` hiện tại** (không ghi đè thành `actual_quantity`); nếu `S + Δ < R` thì báo `409` và giữ nguyên `PENDING` (`SC15`, `SC18`).
- Ba trạng thái cuối của yêu cầu điều chỉnh là `APPROVED`, `REJECTED`, `WITHDRAWN` — không thể đảo quyết định; rút và duyệt/từ chối đồng thời chỉ một thao tác thắng (`SC04`, `SC13`, `SC18`).
- `PENDING` không tự hết hạn; đánh dấu quá hạn chờ chỉ khi **vượt quá đúng 3 ngày** (`elapsed > 72 giờ`, không đánh dấu tại đúng `3 ngày 0 giây`) (`SC12`).
- Nhân viên kho chỉ xem phiên và yêu cầu điều chỉnh **của chính mình** trên mọi API (list, filter, chi tiết theo ID, **liên kết `recountOfAdjustmentId` D9-01**, và truy vết từ `stock_transactions` hoặc sự cố `T14`) (`SC16`, `SC17`, `SC25`).
- **Thứ tự khóa & Operation Lookup thực tế (`D8-02`, `D9-01`, `D9-02`):** Mọi giao dịch kiểm kê/điều chỉnh tuân thủ thứ tự khóa `inventory_balances -> stock_adjustment_requests -> stock_counts / stock_count_sessions` (`FOR UPDATE`) và chỉ đánh giá `clock.instant()` sau khi đã nắm đủ lock. Tra cứu `GET /api/inventory/operations/{operationType}/{requestKey}` ánh xạ đích danh theo loại: `OPEN`/`EXTEND`/`CANCEL_COUNT_SESSION` → `sessionId`; `SUBMIT_COUNT` → `countId`; `APPROVE`/`REJECT`/`WITHDRAW_ADJUSTMENT` → `adjustmentId` (hàng `SUCCEEDED` thiếu `resourceId` trả `NEEDS_RECONCILIATION`).

## Review Focus

1. **Bảo toàn trạng thái `EXPIRED` dù trả HTTP `409` (`F13`, `SC02`, `SC07`):** Khi user gọi `extend` hoặc `submit` lúc `now >= expires_at`, DB phải **commit** `status = 'EXPIRED', closed_at = expires_at` (mở khóa sản phẩm ngay) và HTTP trả `409 SESSION_EXPIRED`; kiểm chứng bằng PostgreSQL integration test đọc lại DB ở transaction mới sau `409` (test ở Task 3 & Task 6).
2. **Retry gia hạn sau timeout không tiêu lượt thứ hai (`F14`, `SC02`, `SC07`):** Mở `09:00` (hạn `09:15`), gia hạn lần 1 (`09:14` → `09:25`, key `extend:{id}:step:1`), retry cùng khóa vẫn trả `extensionCount = 1` và `expiresAt = 09:25`; gia hạn lần 2 (`09:24` → `09:35`, key `extend:{id}:step:2`); lần 3 bị chặn `409 MAX_EXTENSIONS_REACHED`; gửi lúc `09:35:00` bị từ chối `409 SESSION_EXPIRED` (test ở Task 3).
3. **Chủ hộ duy nhất đếm lệch (`SC05`):** Chủ hộ đếm lệch `Δ ≠ 0` và tenant không có Chủ hộ khác đủ quyền `inventory.adjust.approve` → lưu `stock_counts`, kết thúc phiên `COMPLETED` mở khóa ngay, **không** tạo `stock_adjustment_requests`, trả `approvalBlockedReason = "NO_OTHER_OWNER_APPROVER"` (test ở Task 4).
4. **Rút và Duyệt/Từ chối đồng thời + Kiểm kê lại khớp vẫn giữ liên kết cũ (`SC04`, `SC13`):** Khóa `stock_adjustment_requests FOR UPDATE` để rút và duyệt đồng thời chỉ ghi đúng 1 trạng thái cuối; nếu rút thắng và đếm lại ra `Δ = 0` → `stock_counts.recount_of_adjustment_id` vẫn lưu tham chiếu bản cũ dù không tạo yêu cầu mới (test ở Task 4, Task 5 & Task 6).
5. **Liên kết sự cố `T14` có thể phục hồi & cách ly phạm vi lịch sử (`F12`, `SC16`, `SC17`, `SC25`, `D9-03`):** Mở phiên kèm `sourceIncidentId` → nếu phiên `CANCELLED`/`EXPIRED` thì chưa gắn kết quả cho sự cố (cho mở phiên khác); khi `COMPLETED` (kể cả `Δ = 0`), `JdbcStockCountStore.submitCount` gọi `ReturnIncidentLinkPort.attachCompletedCount` atomic trong transaction (rollback sạch nếu fail) và `SubmitCountResult` tiếp tục gọi lại hook idempotent cho cả replay (`newlySubmitted = false`) để phục hồi nếu hook chạy ngoài transaction bị ngắt giữa chừng. Khi `APPROVED` chỉ cập nhật `S`, không đụng hạn mức trả; nhân viên Bình không xem được chi tiết phiên hoặc liên kết recount từ yêu cầu của An (`D9-01`).

## Điểm chưa chốt cần xác nhận trước khi thực thi

- `[CHỜ TÍCH HỢP AUTH - XN-AUTH-05]` Cách Inventory kiểm tra “tenant có Chủ hộ khác sở hữu `inventory.adjust.approve` hay không” (`SC05`). Thực tế đã triển khai port `TenantApproverDirectory.checkOtherOwnerApprover(UUID tenantId, UUID excludeUserId)` và `HttpTenantApproverDirectory` gọi `GET /internal/auth/tenants/{tenantId}/has-other-approver?permission=inventory.adjust.approve&excludeUserId=...` (ngoài transaction, suy biến an toàn về `APPROVER_VERIFICATION_UNAVAILABLE` khi Auth chưa cài đặt endpoint này).
- `[ĐÃ CHỐT - XN-DB-04 (Phương án A)]` Migration `infra/postgres/migrations/inventory_db/004_stock_count_sessions.sql` **mặc định `FAIL_ON_SHARED`** (chặn an toàn khi phát hiện `count_session_id` dùng chung trước khi thay đổi dữ liệu và từ chối mọi mode không hợp lệ ngoài `FAIL_ON_SHARED`/`REMAP`). Chỉ cho phép `REMAP` (sinh `session_id` riêng + bảo toàn `legacy_count_session_id` + gắn FK ghép 3 cột `(tenant_id, product_id, count_session_id)`) khi người vận hành cấu hình tường minh `SET ragpos.migration_004_legacy_mode = 'REMAP';` trước khi chạy migration. Verification script: `infra/postgres/checks/verify_inventory_004.psql`.
- `[CẦN CHỐT - XN-ORDER-05]` Hình thức POS đọc trạng thái "Đang kiểm kê" + `expiresAt` và cảnh báo lệch âm `hasPendingNegativeAdjustment` (Plan cung cấp sẵn endpoint internal `POST /internal/inventory/products/count-status` chỉ cấp cho `order-service`).

---

## File Structure

- **Migration & Checks:**
  - Create: `infra/postgres/migrations/inventory_db/004_stock_count_sessions.sql`
  - Create: `infra/postgres/checks/verify_inventory_004.psql`
- **Domain (`com.ragpos.inventory_service.domain.*`):**
  - Create: `domain/model/CountSessionStatus.java` (`OPEN`, `COMPLETED`, `CANCELLED`, `EXPIRED`)
  - Create: `domain/model/AdjustmentStatus.java` (`PENDING`, `APPROVED`, `REJECTED`, `WITHDRAWN`)
  - Create: `domain/model/DiscrepancyReason.java` (`DAMAGED`, `LOST`, `UNRECORDED_SALE`, `WRONG_RECORD`, `UNKNOWN`, `OTHER`)
  - Create: `domain/service/StockCountPolicy.java`
- **Application (`com.ragpos.inventory_service.application.*`):**
  - Create: `application/port/out/StockCountStore.java`, `StockCountQueryStore.java`, `AdjustmentStore.java`, `TenantApproverDirectory.java`, `ReturnIncidentLinkPort.java`
  - Create: `application/command/OpenCountSession.java` (`SC01`, `SC04`, `SC10`, `SC11`, `SC22`, `F12`)
  - Create: `application/command/ManageCountSession.java` (extend `SC02`/`SC07`/`F13`/`F14`, cancel `SC03`, expire batch)
  - Create: `application/command/SubmitCountResult.java` (`SC05`, `SC08`, `SC09`, `SC19`, `SC20`, `SC24`, `F12`, `F13`)
  - Create: `application/command/ProcessAdjustmentRequest.java` (approve `SC15`/`SC18`, reject `SC13`, withdraw `SC04`)
  - Create: `application/query/QueryStockCounts.java` (`SC12`, `SC16`, `SC17`, `SC21`, `SC22`, `SC25`)
- **Adapters (`com.ragpos.inventory_service.adapter.*`):**
  - Create: `adapter/out/client/HttpTenantApproverDirectory.java`
  - Create: `adapter/out/persistence/JdbcActiveCountLockChecker.java` (`@Primary` thay `NoOpActiveCountLockChecker`)
  - Create: `adapter/out/persistence/FailClosedReturnIncidentLinkPort.java` (fail-closed mặc định ở GĐ 2; override bởi adapter Plan 07)
  - Create: `adapter/out/persistence/JdbcStockCountStore.java`, `JdbcStockCountQueryStore.java`, `JdbcAdjustmentStore.java`
  - Create: `adapter/in/scheduler/CountSessionExpiryScheduler.java` (`@Scheduled(fixedDelayString = "${inventory.count.expiry-poll-ms:30000}")`)
  - Create: `adapter/in/web/StockCountController.java`, `StockAdjustmentController.java`
  - Modify: `adapter/in/web/InternalInventoryController.java` (thêm `POST /internal/inventory/products/count-status` chỉ cấp cho `order-service`)
  - Modify: `adapter/out/persistence/JdbcBalanceStore.java` (trả thêm `isBeingCounted` & `hasPendingNegativeAdjustment` không lộ chi tiết phiên)
- **Tests (`services/inventory-service/src/test/java/com/ragpos/inventory_service/`):**
  - Create: `domain/service/StockCountPolicyTest.java`
  - Create: `application/command/OpenAndManageCountSessionTest.java`
  - Create: `application/command/SubmitCountResultTest.java`
  - Create: `application/command/ProcessAdjustmentRequestTest.java`
  - Create: `adapter/in/web/StockCountControllersTest.java`
  - Create: `StockCountPostgresIntegrationTest.java` (`INVENTORY_TEST_JDBC_URL`)

---

### Task 1: Migration `004_stock_count_sessions.sql` & Domain Policy (`StockCountPolicy`)

**Files:**
- Create: `infra/postgres/migrations/inventory_db/004_stock_count_sessions.sql`
- Create: `infra/postgres/checks/verify_inventory_004.psql`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/domain/model/CountSessionStatus.java`, `AdjustmentStatus.java`, `DiscrepancyReason.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/domain/service/StockCountPolicy.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/domain/service/StockCountPolicyTest.java`

**Interfaces:**
- Produces:
  - `StockCountPolicy`:
    - `INITIAL_DURATION = Duration.ofMinutes(15)`
    - `EXTENSION_STEP = Duration.ofMinutes(10)`
    - `MAX_EXTENSIONS = 2`
    - `MAX_TOTAL_DURATION = Duration.ofMinutes(35)`
    - `OVERDUE_PENDING_THRESHOLD = Duration.ofDays(3)`
    - `nextExpiresAt(Instant openedAt, Instant currentExpiresAt, int extensionCount, Instant now)` -> `Instant` (bảo đảm `newExpiresAt <= openedAt + 35 phút`)
    - `isOverduePending(Instant createdAt, Instant now)` -> `boolean` (`Duration.between(createdAt, now).compareTo(OVERDUE_PENDING_THRESHOLD) > 0`)
    - `validateDiscrepancyReason(BigDecimal delta, DiscrepancyReason reason, String detail)` -> `void`

- [x] **Step 1: Viết failing unit test `StockCountPolicyTest`**

```java
@Test
void enforcesExtensionLimits35MinuteCapAndStrictlyOverThreeDaysOverdueRule() {
    Instant opened = Instant.parse("2026-12-13T09:00:00Z");
    assertEquals(Instant.parse("2026-12-13T09:25:00Z"),
            StockCountPolicy.nextExpiresAt(opened, opened.plusSeconds(900), 0, opened.plusSeconds(840)));
    assertEquals(Instant.parse("2026-12-13T09:35:00Z"),
            StockCountPolicy.nextExpiresAt(opened, opened.plusSeconds(1500), 1, opened.plusSeconds(1440)));
    var exMax = assertThrows(InventoryException.class,
            () -> StockCountPolicy.nextExpiresAt(opened, opened.plusSeconds(2100), 2, opened.plusSeconds(2000)));
    assertEquals("MAX_EXTENSIONS_REACHED", exMax.code());
    assertFalse(StockCountPolicy.isOverduePending(opened, opened.plus(Duration.ofDays(3))));
    assertTrue(StockCountPolicy.isOverduePending(opened, opened.plus(Duration.ofDays(3)).plusSeconds(60)));
    assertDoesNotThrow(() -> StockCountPolicy.validateDiscrepancyReason(BigDecimal.ZERO, null, null));
    assertDoesNotThrow(() -> StockCountPolicy.validateDiscrepancyReason(new BigDecimal("-5"), DiscrepancyReason.UNKNOWN, null));
    assertThrows(InventoryException.class,
            () -> StockCountPolicy.validateDiscrepancyReason(new BigDecimal("-5"), DiscrepancyReason.OTHER, "   "));
}
```

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=StockCountPolicyTest`
Expected: FAIL.

- [x] **Step 3: Viết `004_stock_count_sessions.sql`, `verify_inventory_004.psql` và implement enums + `StockCountPolicy`**
  - Nội dung `004_stock_count_sessions.sql` (an toàn trên cả DB sạch lẫn DB đã có dữ liệu `stock_counts` cũ — `F20`, `V3-07`, `XN-DB-04`):
    - Tạo `stock_count_sessions(session_id UUID PK, legacy_count_session_id UUID, tenant_id UUID NOT NULL, product_id UUID NOT NULL, counted_by UUID NOT NULL, status VARCHAR(15) CHECK IN ('OPEN','COMPLETED','CANCELLED','EXPIRED'), cutoff_on_hand NUMERIC(18,3) NOT NULL CHECK (>= 0), cutoff_version BIGINT NOT NULL CHECK (>= 0), opened_at TIMESTAMPTZ NOT NULL, expires_at TIMESTAMPTZ NOT NULL, extension_count SMALLINT NOT NULL DEFAULT 0 CHECK (extension_count BETWEEN 0 AND 2), closed_at TIMESTAMPTZ, cancelled_by UUID, cancel_reason TEXT, recount_of_count_id UUID, recount_of_adjustment_id UUID, source_incident_id UUID, UNIQUE(tenant_id, session_id), UNIQUE(tenant_id, product_id, session_id), FK(tenant_id, product_id) -> inventory_balances)`.
    - **Preflight `XN-DB-04` (Đã chốt Phương án A) & Backfill không mất dòng (`V3-07`):**
      - Vì baseline `04_inventory.sql` chỉ có `UNIQUE (tenant_id, product_id, count_session_id)`, dữ liệu cũ có thể chứa nhiều dòng cùng `count_session_id` nhưng khác `product_id` hoặc khác `tenant_id`. **Tuyệt đối không** dùng `INSERT ... ON CONFLICT DO NOTHING` vì sẽ âm thầm bỏ mất phiên trùng ID hoặc gán nhầm kết quả kiểm kê của sản phẩm này vào phiên sản phẩm khác!
      - *Preflight check bắt buộc trước khi tạo bảng/backfill:* đọc `ragpos.migration_004_legacy_mode` (mặc định **`FAIL_ON_SHARED`**; chỉ chấp nhận `'FAIL_ON_SHARED'` hoặc `'REMAP'`, mọi giá trị khác đều `RAISE EXCEPTION` từ chối ngay không fallback). Nếu có `count_session_id` dùng chung (`COUNT(*) > 1`) và mode là `FAIL_ON_SHARED`, dừng migration an toàn với hướng dẫn kiểm tra/xử lý tay hoặc bật tường minh `SET ragpos.migration_004_legacy_mode = 'REMAP'`.
      - *Cách chạy từng mode:*
        - Kiểm tra preflight & chạy mặc định (chặn shared `count_session_id`): `psql -U postgres -d inventory_db -v ON_ERROR_STOP=1 -f infra/postgres/migrations/inventory_db/004_stock_count_sessions.sql`
        - Chỉ khi người vận hành xác nhận remap giữ nguyên `legacy_count_session_id`: `psql -U postgres -d inventory_db -v ON_ERROR_STOP=1 -c "SET ragpos.migration_004_legacy_mode = 'REMAP'" -f infra/postgres/migrations/inventory_db/004_stock_count_sessions.sql` (hoặc wrapper `\ir` trong cùng session).
      - *Backfill khi không có shared group hoặc đang chạy `REMAP`:*
        1. Với mọi dòng `stock_counts` có `count_session_id` là duy nhất toàn bảng: chèn `stock_count_sessions(session_id = count_session_id, legacy_count_session_id = count_session_id, tenant_id, product_id, ...)` với `status = 'COMPLETED'`.
        2. Với các dòng có `count_session_id` bị dùng chung (chỉ chạy khi bật `REMAP`): giữ nguyên `legacy_count_session_id = old_count_session_id`, sinh `new_session_id = gen_random_uuid()` riêng cho từng cặp `(tenant_id, product_id, old_count_session_id)`, chèn đủ bản ghi `stock_count_sessions` và cập nhật `stock_counts.count_session_id = new_session_id` trong cùng transaction migration trước khi gắn FK.
        3. Gắn **FK ghép 3 cột** đảm bảo đúng cả tenant, sản phẩm lẫn phiên:
           `ALTER TABLE stock_counts ADD CONSTRAINT stock_counts_session_fk FOREIGN KEY (tenant_id, product_id, count_session_id) REFERENCES stock_count_sessions (tenant_id, product_id, session_id);`
    - Partial unique `stock_count_sessions_open_product_uq ON stock_count_sessions(tenant_id, product_id) WHERE status = 'OPEN'` và `stock_count_sessions_open_user_uq ON stock_count_sessions(tenant_id, counted_by) WHERE status = 'OPEN'`.
    - Index `stock_count_sessions_open_expiry_idx ON stock_count_sessions(status, expires_at) WHERE status = 'OPEN'`.
    - Mở rộng `stock_counts`: thêm `reason_code VARCHAR(30)`, `recount_of_count_id UUID`, `recount_of_adjustment_id UUID`, `source_incident_id UUID`.
    - Mở rộng `stock_adjustment_requests`: thêm `withdrawn_at TIMESTAMPTZ`, `withdraw_reason TEXT`; dùng khối `DO $$ ... $$` tra `pg_constraint` trên bảng `stock_adjustment_requests` để gỡ an toàn hai CHECK unnamed từ baseline (`status IN (...)` và `status = 'PENDING' OR (decided_by IS NOT NULL AND decided_at IS NOT NULL)`) rồi tạo hai CHECK có tên rõ ràng:
      - `stock_adjustment_requests_status_chk`: `status IN ('PENDING','APPROVED','REJECTED','WITHDRAWN')`
      - `stock_adjustment_requests_decision_chk`: `(status = 'PENDING') OR (status = 'WITHDRAWN' AND withdrawn_at IS NOT NULL AND btrim(COALESCE(withdraw_reason, '')) <> '') OR (status IN ('APPROVED','REJECTED') AND decided_by IS NOT NULL AND decided_at IS NOT NULL)`
    - `verify_inventory_004.psql` (`V2-04`, `V3-07`): chạy **ngay sau khi áp dụng `004_stock_count_sessions.sql` trên schema `003` (14 bảng)**, kiểm tra chính xác **15 bảng `public`** theo tên (14 bảng sau `003` + `stock_count_sessions`), cột `legacy_count_session_id`, FK ghép `(tenant_id, product_id, count_session_id)`, các cột mới trên `stock_counts` và `stock_adjustment_requests`, 2 partial unique index phiên `OPEN`, 2 named CHECK cho `WITHDRAWN`, số dòng `stock_count_sessions >= stock_counts` (0 dòng bị rơi, không có orphan) và bản ghi `004_stock_count_sessions` trong `ragpos_meta.schema_migrations`.

- [x] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=StockCountPolicyTest`
Expected: PASS.

- [x] **Step 5: Commit** (`feat(inventory): add stock count schema and domain policies` — checkpoint `3e66a99`)

---

### Task 2: Mở Phiên Kiểm kê, Hook `T14` & Khóa mềm (`OpenCountSession`, `JdbcActiveCountLockChecker`)

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/port/out/StockCountStore.java`, `ReturnIncidentLinkPort.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/OpenCountSession.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcStockCountStore.java`, `JdbcActiveCountLockChecker.java`, `NoOpReturnIncidentLinkPort.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/OpenAndManageCountSessionTest.java`

**Interfaces:**
- Consumes: `ProductCatalogClient`, `ReturnIncidentLinkPort`, `Clock`, `OperationRequestSupport`.
- Produces:
  - `ReturnIncidentLinkPort`: `validateIncidentForProduct(UUID tenantId, UUID incidentId, UUID productId)` và `attachCompletedCount(UUID tenantId, UUID incidentId, UUID countId)` (cài đặt thật ở Plan 07).
  - `OpenCountSession.execute(OpenCommand cmd)` -> `CountSessionView(UUID sessionId, UUID productId, String status, Instant openedAt, Instant expiresAt, int extensionCount, int maxExtensions, UUID recountOfAdjustmentId, UUID recountOfCountId, UUID sourceIncidentId)` — **không trả `cutoffOnHand` (`S`) lúc mở phiên** (`SC08`, `SC09`).
  - `JdbcActiveCountLockChecker` (`@Primary`): kiểm tra `EXISTS (SELECT 1 FROM stock_count_sessions WHERE tenant_id = :tenantId AND product_id IN (...) AND status = 'OPEN' AND expires_at > now())`.

- [x] **Step 1: Viết failing tests trong `OpenAndManageCountSessionTest`**

**Test Scenarios (TDD — RED → GREEN, mỗi scenario cài thành `@Test` riêng có assertion cụ thể):**
1. `blocksOpenWhenProductHasActiveReservationPendingAdjustmentOrDuplicateSession`:
   - *Action & Assertions:* (a) SP có reservation `ACTIVE` (kể cả `requires_reconciliation=true`) → `assertThrows(409, "PRODUCT_HAS_ACTIVE_RESERVATION")`; (b) cùng user đã có phiên `OPEN` trên SP khác → `assertThrows(409, "USER_ALREADY_HAS_OPEN_SESSION")` trả kèm `activeSessionId`; (c) người khác đã có phiên `OPEN` hoặc có yêu cầu `PENDING` trên cùng SP → `assertThrows(409)`.
2. `allowsParallelSessionsOnDifferentProductsAndOmitsCutoffOnHandFromOpenDto`:
   - *Action & Assertions:* An mở X lúc `09:00` và Bình mở Y lúc `09:00` → cả hai thành công với `expiresAt = 09:15`, `CountSessionView` không chứa trường `cutoffOnHand`; truyền `sourceIncidentId` gọi `ReturnIncidentLinkPort.validateIncidentForProduct` và lưu `sourceIncidentId`.
   - *RED:* Fail do chưa có `OpenCountSession`.

- [x] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=OpenAndManageCountSessionTest`
Expected: FAIL.

- [x] **Step 3: Implement `OpenCountSession`, `JdbcStockCountStore`, `JdbcActiveCountLockChecker`, `NoOpReturnIncidentLinkPort`**
  - Trong transaction mở phiên: expire trước các phiên quá hạn của `productId` và `actorId`, khóa `inventory_balances ... FOR UPDATE`, kiểm tra không có `stock_reservations(status='ACTIVE')` và không có `stock_adjustment_requests(status='PENDING')`, chèn `stock_count_sessions`.

- [x] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=OpenAndManageCountSessionTest`
Expected: PASS.

- [x] **Step 5: Commit** (`feat(inventory): implement stock count session lifecycle and locking` — checkpoint `fe85b06`)

---

### Task 3: Gia hạn Idempotent (`F14`), Hủy phiên & Tự động Hết hạn Không Rollback (`F13`)

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/ManageCountSession.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/scheduler/CountSessionExpiryScheduler.java`
- Modify: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcStockCountStore.java`
- Modify: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/OpenAndManageCountSessionTest.java`

**Interfaces:**
- Produces:
  - `sealed interface ExtendOutcome permits ExtendOutcome.Extended, ExtendOutcome.Expired` (store method `@Transactional` **commit** `EXPIRED` và trả `ExtendOutcome.Expired` thay vì ném `RuntimeException`; `ManageCountSession.extend(...)` bên ngoài transaction ném `InventoryException(409, "SESSION_EXPIRED")` sau khi DB đã commit `EXPIRED` — `F13`).
  - `ManageCountSession.extend(UUID tenantId, UUID actorId, UUID sessionId, String requestKey)` -> `CountSessionView`.
  - `ManageCountSession.cancel(UUID tenantId, UUID actorId, boolean isOwner, UUID sessionId, String reason, String requestKey)` -> `CountSessionView`.
  - `ManageCountSession.expireOverdueSessions(Instant now)` -> `int`.

- [x] **Step 1: Thêm failing tests vào `OpenAndManageCountSessionTest`**

**Test Scenarios (TDD — RED → GREEN):**
1. `extendsUpToTwoTimesIdempotentlyAndCommitsExpiredOnLateAttempt`:
   - *Precondition:* Mở phiên `09:00` (`expiresAt=09:15`).
   - *Action & Assertions:* (a) Gia hạn #1 lúc `09:14` với `key="ext-1"` → `assertEquals(09:25, expiresAt)`, `assertEquals(1, extensionCount)`; (b) retry lúc `09:14:30` cùng `key="ext-1"` → replay `09:25` và `extensionCount=1` (không tiêu lượt #2); (c) gia hạn #2 lúc `09:24` với `key="ext-2"` → `09:35`, `extensionCount=2`; (d) gia hạn #3 lúc `09:30` với `key="ext-3"` → `assertThrows(409, "MAX_EXTENSIONS_REACHED")`; (e) gọi `extend` lúc `09:35:00` (`now >= expiresAt`) → store trả `ExtendOutcome.Expired` (đã commit `EXPIRED`), service ném `409 SESSION_EXPIRED`.
2. `enforcesCancelPermissionsAndOwnerReasonRequirement`:
   - *Action & Assertions:* Bình hủy phiên của An → `assertThrows(403)`; Chủ hộ hủy phiên của An thiếu lý do → `assertThrows(400, "CANCEL_REASON_REQUIRED")`; Chủ hộ hủy với lý do `"Cần nhập gấp"` → `status="CANCELLED"`, mở khóa ngay, `0` bản ghi `stock_counts`.
   - *RED:* Fail do chưa có `ManageCountSession`.

- [x] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=OpenAndManageCountSessionTest`
Expected: FAIL.

- [x] **Step 3: Implement `ManageCountSession` (với `ExtendOutcome` tách ranh giới commit/lỗi) và `CountSessionExpiryScheduler`**

- [x] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=OpenAndManageCountSessionTest`
Expected: PASS.

- [x] **Step 5: Commit** (`feat(inventory): implement stock count session lifecycle and locking` — checkpoint `fe85b06`)

---

### Task 4: Xem Đối chiếu Sau nhập (`Blind Preview`) & Gửi Kết quả Kiểm kê (`SubmitCountResult`)

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/port/out/TenantApproverDirectory.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/client/HttpTenantApproverDirectory.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/SubmitCountResult.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/SubmitCountResultTest.java`

**Interfaces:**
- Consumes: `StockCountStore`, `TenantApproverDirectory`, `ReturnIncidentLinkPort`, `ProductCatalogClient`, `OperationRequestSupport`.
- Produces:
  - `SubmitCountResult.previewDelta(UUID tenantId, UUID actorId, UUID sessionId, BigDecimal actualQuantity)` -> `CountPreviewResult(BigDecimal cutoffSystemQuantity, BigDecimal actualQuantity, BigDecimal deltaQuantity, boolean reasonRequired)`.
  - `sealed interface SubmitOutcome permits SubmitOutcome.Submitted, SubmitOutcome.Expired` (bảo toàn commit `EXPIRED` khi gửi muộn lúc `now >= expires_at` rồi mới trả `409 SESSION_EXPIRED` — `F13`).
  - `SubmitCountResult.submit(SubmitCommand cmd)` -> `CountSubmissionResult(UUID countId, UUID sessionId, BigDecimal systemQuantity, BigDecimal actualQuantity, BigDecimal deltaQuantity, UUID adjustmentId, String adjustmentStatus, String approvalBlockedReason, UUID sourceIncidentId)`.

- [x] **Step 1: Viết failing tests trong `SubmitCountResultTest`**

**Test Scenarios (TDD — RED → GREEN):**
1. `rejectsInvalidActualQuantityInPreviewWithoutRevealingSystemStock`: `previewDelta` với `-1` hoặc `1.25` cho sản phẩm `chai(scale=0)` → `assertThrows(400)`, không lộ `cutoffSystemQuantity`.
2. `completesZeroDeltaRecountAndAttachesSourceIncidentLink`: `cutoff=100, actual=100 (delta=0)` kèm `recountOfAdjustmentId=oldAdj` và `sourceIncidentId=inc1` → `status="COMPLETED"`, mở khóa, `adjustmentId == null`, `stock_counts` lưu cả hai liên kết, gọi `ReturnIncidentLinkPort.attachCompletedCount(tenant, inc1, countId)`.
3. `savesCountWithoutPendingRequestForSoleOwner`: Chủ hộ gửi `delta=-5` khi `hasAnotherOwnerApprover == false` → `status="COMPLETED"`, `adjustmentId == null`, `assertEquals("NO_OTHER_OWNER_APPROVER", result.approvalBlockedReason())`.
4. `createsPendingAdjustmentForStaffAndCommitsExpiredOnLateSubmit`: nhân viên gửi `delta=-5, reason=DAMAGED` → `adjustmentId != null, status="PENDING"`, `S`/`R` không đổi, replay trả cùng `countId`/`adjustmentId`; gửi lúc `now >= expiresAt` → store trả `SubmitOutcome.Expired` (commit `EXPIRED`) và service ném `409 SESSION_EXPIRED`.
   - *RED:* Fail do chưa có `SubmitCountResult`.

- [x] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=SubmitCountResultTest`
Expected: FAIL.

- [x] **Step 3: Implement `SubmitCountResult`, `TenantApproverDirectory`, `HttpTenantApproverDirectory`**

- [x] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=SubmitCountResultTest`
Expected: PASS.

- [x] **Step 5: Commit** (`feat(inventory): implement blind count preview and result submission` — `7ee33ff`)

---

### Task 5: Duyệt, Từ chối & Rút Yêu cầu Điều chỉnh (`FR-INV05`, `ProcessAdjustmentRequest`)

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/port/out/AdjustmentStore.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/ProcessAdjustmentRequest.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcAdjustmentStore.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/ProcessAdjustmentRequestTest.java`

**Interfaces:**
- Consumes: `OperationRequestSupport`, `ActiveCountLockChecker`.
- Produces:
  - `ProcessAdjustmentRequest.approve(UUID tenantId, UUID actorId, boolean isOwner, Set<String> permissions, UUID adjustmentId, String requestKey)` -> `AdjustmentDecisionResult(UUID adjustmentId, String status, UUID transactionId, BigDecimal onHandBefore, BigDecimal onHandAfter, BigDecimal reservedAfter)`.
  - `ProcessAdjustmentRequest.reject(UUID tenantId, UUID actorId, boolean isOwner, Set<String> permissions, UUID adjustmentId, String decisionReason, String requestKey)` -> `AdjustmentDecisionResult`.
  - `ProcessAdjustmentRequest.withdraw(UUID tenantId, UUID actorId, UUID adjustmentId, String withdrawReason, String requestKey)` -> `AdjustmentDecisionResult`.

- [x] **Step 1: Viết failing tests trong `ProcessAdjustmentRequestTest`**

**Test Scenarios (TDD — RED → GREEN):**
1. `appliesDeltaToCurrentOnHandAfterSubsequentSaleAndReplaysIdempotently`: mốc `S=100`, đếm `95` (`delta=-5`); sau gửi bán `10` nên `S hiện tại = 90, R = 0`; Chủ hộ khác người gửi duyệt với `key="app-1"` → `assertEquals(90, onHandBefore)`, `assertEquals(85, onHandAfter)`, ghi đúng 1 `ADJUSTMENT −5`; retry `key="app-1"` trả cùng `transactionId`.
2. `blocksSelfApprovalAndBelowReservedAndEnforcesTerminalStates`: `S=4, R=3, delta=-2` → (a) người gửi tự duyệt → `assertThrows(403, "SELF_APPROVAL_FORBIDDEN")`; (b) Chủ hộ khác duyệt (`4-2=2 < 3`) → `assertThrows(409, "ADJUSTMENT_BELOW_RESERVED")`, vẫn `PENDING`, `0` dòng sổ kho; (c) từ chối thiếu lý do → `assertThrows(400)`; từ chối có lý do → `REJECTED`; (d) thử duyệt sau `REJECTED` → `assertThrows(409, "ALREADY_DECIDED")`.
3. `allowsOnlyRequesterToWithdrawPendingWithReason`: người gửi rút `PENDING` có lý do → `WITHDRAWN`, `S` không đổi; Chủ hộ hoặc nhân viên khác gọi rút yêu cầu của người gửi → `assertThrows(403)`.
   - *RED:* Fail do chưa có `ProcessAdjustmentRequest`.

- [x] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=ProcessAdjustmentRequestTest`
Expected: FAIL.

- [x] **Step 3: Implement `ProcessAdjustmentRequest` và `JdbcAdjustmentStore`**
  - Trong `approve`: khóa `stock_adjustment_requests FOR UPDATE`, `stock_counts FOR UPDATE`, `inventory_balances FOR UPDATE`; cập nhật chỉ `inventory_balances.on_hand_quantity` (`currentS + delta`), không bao giờ chạm dữ liệu trả hàng (`T14`).

- [x] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=ProcessAdjustmentRequestTest`
Expected: PASS.

- [x] **Step 5: Commit** (`feat(inventory): implement adjustment approval rejection and withdrawal` — `87973bf`)

---

### Task 6: Lịch sử Kiểm kê Phân quyền, Trạng thái POS, REST Controllers & Postgres Integration Tests

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/query/QueryStockCounts.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/web/StockCountController.java`, `StockAdjustmentController.java`
- Modify: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/web/InternalInventoryController.java`
- Modify: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcBalanceStore.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/adapter/in/web/StockCountControllersTest.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/StockCountPostgresIntegrationTest.java`

**Interfaces:**
- Produces (Public REST):
  - `GET /api/inventory/counts/sessions/active` (`inventory.count`)
  - `POST /api/inventory/counts/sessions` (`inventory.count`, `Idempotency-Key`, `operation_type = OPEN_COUNT_SESSION`, hỗ trợ `recountOfAdjustmentId` và `sourceIncidentId`)
  - `POST /api/inventory/counts/sessions/{sessionId}/extend` (`inventory.count`, `Idempotency-Key`, `operation_type = EXTEND_COUNT_SESSION`)
  - `POST /api/inventory/counts/sessions/{sessionId}/cancel` (`inventory.count` hoặc `OWNER`, `Idempotency-Key`, `operation_type = CANCEL_COUNT_SESSION`)
  - `POST /api/inventory/counts/sessions/{sessionId}/preview` (`inventory.count`)
  - `POST /api/inventory/counts/sessions/{sessionId}/submit` (`inventory.count`, `Idempotency-Key`, `operation_type = SUBMIT_COUNT`)
  - `GET /api/inventory/counts/sessions` & `GET /api/inventory/counts/sessions/{sessionId}` (`inventory.history.read` hoặc `inventory.count`) — `OWNER` xem toàn hộ; nhân viên chỉ xem phiên mình (`AND counted_by = :actorId`).
  - `GET /api/inventory/adjustments` & `GET /api/inventory/adjustments/{adjustmentId}` (`inventory.history.read` hoặc `inventory.adjust.approve`) — lọc `status`, trả `isOverdue (> 3 ngày)`, `currentOnHand`, `currentReserved`, `projectedOnHand`, `sourceIncidentId`; `OWNER` xem toàn hộ, nhân viên chỉ xem của mình.
  - `POST /api/inventory/adjustments/{adjustmentId}/approve` (`OWNER` + `inventory.adjust.approve`, `Idempotency-Key`, `operation_type = APPROVE_ADJUSTMENT`)
  - `POST /api/inventory/adjustments/{adjustmentId}/reject` (`OWNER` + `inventory.adjust.approve`, `Idempotency-Key`, `operation_type = REJECT_ADJUSTMENT`)
  - `POST /api/inventory/adjustments/{adjustmentId}/withdraw` (`inventory.count`, chỉ `requested_by`, `Idempotency-Key`, `operation_type = WITHDRAW_ADJUSTMENT`)
- Produces (Internal REST — chỉ `order-service`):
  - `POST /internal/inventory/products/count-status` (`tenantId`, `productIds[]`) -> `{ productId, isBeingCounted, countSessionExpiresAt, hasPendingNegativeAdjustment }` (không lộ chi tiết phiên `SC21`, `SC22`, `SC25`).

- [x] **Step 1: Viết failing tests trong `StockCountControllersTest` và `StockCountPostgresIntegrationTest`**
  - `StockCountControllersTest`: xác minh phân quyền toàn bộ endpoints và đúng tên `operation_type` chuẩn (`V3-03`); Bình gọi `GET /api/inventory/counts/sessions/{anSessionId}`, `GET /api/inventory/adjustments/{anAdjId}` hoặc `GET /api/inventory/operations/{OPEN_COUNT_SESSION|EXTEND_COUNT_SESSION|CANCEL_COUNT_SESSION|SUBMIT_COUNT|WITHDRAW_ADJUSTMENT}/{anKey}` (`SC17`, `V2-05`, đối chiếu `actor_user_id`) đều nhận `403`/`404`; nhân viên tra `APPROVE_ADJUSTMENT`/`REJECT_ADJUSTMENT` → `403`; `product-service` gọi `/internal/inventory/products/count-status` bị chặn `403`, chỉ `order-service` được phép (`200`).
  - `StockCountPostgresIntegrationTest` (`INVENTORY_TEST_JDBC_URL`):
    - **Test DB đúng trình tự Phase 2 & backfill legacy dùng chung `count_session_id` (`F20`, `V2-04`, `V3-07`):**
      - DB sạch: baseline (11 bảng) → `002` (14 bảng) → `verify_inventory_002.psql` → `003` (`inventory_alerts_shared_schema`, 14 bảng) → `verify_inventory_003.psql` → `004` → `verify_inventory_004.psql` (15 bảng).
      - **DB có dữ liệu legacy trùng `count_session_id` (`V3-07B`, `XN-DB-04`):** nạp sẵn 3 dòng `stock_counts` dùng chung đúng 1 `count_session_id = S-SHARED`: `(tenantA, prodX, S-SHARED)`, `(tenantA, prodY, S-SHARED)` và `(tenantB, prodZ, S-SHARED)`, cùng 1 dòng có `count_session_id` riêng `(tenantA, prodW, S-UNIQ)` → chạy `004` ở mode mặc định `FAIL_ON_SHARED` phải dừng an toàn & rollback; chế độ không hợp lệ phải lỗi; chạy tường minh với `SET ragpos.migration_004_legacy_mode = 'REMAP'` thành công không rơi bất kỳ dòng nào (`stock_count_sessions` có đủ 4 phiên), tất cả đều bảo toàn `legacy_count_session_id`, mỗi dòng `stock_counts` khớp đúng `(tenant_id, product_id, count_session_id)` của mình, thử chèn dòng `stock_counts` trỏ chéo `product_id`/`tenant_id` bị FK `stock_counts_session_fk` từ chối (`23503`), và chạy lại `004` lần 2 không lỗi & không tạo phiên trùng.
    - **Test F13 (commit-safe expiry):** gọi `extend` và `submit` sau `expires_at` → nhận `409 SESSION_EXPIRED` VÀ truy vấn mới trong PostgreSQL xác nhận `stock_count_sessions.status = 'EXPIRED'` đã được lưu bền vững, sản phẩm đã mở khóa!
    - **Test concurrency:** 2 user mở cùng SP (chỉ 1 thắng); 1 user mở 2 SP (chỉ 1 thắng); rút và duyệt đồng thời trên cùng `adjustmentId` (chỉ 1 trạng thái cuối).

- [x] **Step 2: Chạy tests xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=StockCountControllersTest`
Expected: FAIL.

- [x] **Step 3: Implement `QueryStockCounts`, `StockCountController`, `StockAdjustmentController`, cập nhật `InternalInventoryController` và `JdbcBalanceStore`**

- [x] **Step 4: Chạy toàn bộ test suite & verify**

Run: `bash ./mvnw -B verify` (từ `services/inventory-service`)
Expected: `BUILD SUCCESS`, toàn bộ unit tests và `MockMvc` tests xanh (bao gồm hồi quy Plan 02).
Khi có PostgreSQL local: chạy thêm với `INVENTORY_TEST_JDBC_URL` và `verify_inventory_004.psql`.

- [x] **Step 5: Commit** (`feat(inventory): expose count history adjustment and POS status APIs` — `89184de`)

---

## Acceptance Criteria & Verification

- [x] Toàn bộ `FR-INV04`, `FR-INV05` và các quy tắc BE thuộc `SC01–SC25` đã được cài đặt & kiểm chứng nội bộ (*Verified internally* bằng unit/MockMvc + PostgreSQL 17.10; các phần liên service *Pending external integration* gồm Auth `XN-AUTH-05`, Order `XN-ORDER-05`, Return `T14` Plan 07, và UI ở Plan 05).
- [x] `F13` (commit `EXPIRED` không bị rollback khi trả `409`), `F14` (retry gia hạn không tiêu lượt) và `F12` (hook liên kết `sourceIncidentId` + phục hồi `D9-03`) được kiểm chứng đầy đủ.
- [x] Kiểm chứng DB tách 4 bước (`F20`): `smoke_inventory.psql` pass 11 assertions trên baseline (trước 004), `smoke_inventory_post_004.psql` pass 11 assertions sau 004 (`stock_counts_session_fk`, partial unique locks, `WITHDRAWN`), `verify_inventory_002/003/004.psql` và kiểm thử legacy `FAIL_ON_SHARED` / `REMAP` pass trên PG 17.10 cô lập.
- [x] Concurrency & rollback matrix (`StockCountPostgresIntegrationTest.d1008ExtendedConcurrencyAndFailureRollbackMatrixInPostgres`) và real Jackson FE–BE contract (`StockCountControllersTest.d1008MatchesAndVerifiesExactStockCountContractJsonFixture`) đều PASS trên PG 17.10 cô lập (`0` skipped).
- [x] `mvnw -B verify` xanh tại `services/inventory-service`.
