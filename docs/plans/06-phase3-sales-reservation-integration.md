# Phase 3 · Sales Reservation, Issue & Reconciliation (BE + FE Kho) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.
> **Đợt 17.** Kết quả mới nhất ở cuối tài liệu. Các bảng đợt 15–16 lưu lịch sử. Đã thay key theo lượt và callback cũ. Chờ review độc lập đợt 17 và thử chung trước rollout.

**Goal:** Triển khai đầy đủ nghiệp vụ giữ hàng (`FR-INV08`), xuất bán (`FR-INV09`), phối hợp chốt giá `P15` lúc giữ thành công (`F05`), theo dõi hết hạn/đối soát (`R01–R18`, gồm cảnh báo `RECONCILIATION_OVERDUE` `F06` và `LATE_PAYMENT_AFTER_RELEASE` `R17`), phát sự kiện `RESERVATION_EXPIRED` qua Outbox (`F03`), chi tiết `R` trên kho (`R18`) và tab Lịch sử giữ hàng (`FR-INV07`) trong `inventory-service` và `web/` (phạm vi kho).

**Architecture:** `inventory-service` sở hữu `stock_reservations`, `stock_reservation_items`, `reservation_history`, `stock_transactions (SALE_OUT)` và `reservation_reconciliations` (migration `005_sales_reconciliation.sql`). **Inventory không sở hữu giá bán** — vì `product_db` và `inventory_db` là 2 database tách biệt không dùng 2PC hay broker (`G4`), **hai lần đọc live không tạo ra distributed atomicity giữa 2 DB (`V3-06`)**. Thay vào đó, chốt giá `P15` dùng cơ chế **2-Phase Verify-and-Compensate có phục hồi sau crash (`V2-07`, `V3-06`)**: (1) trước khi khóa tồn, kiểm tra live `ProductCatalogClient.findByIds` (`sellingPrice`, `status`, `version`, `priceUpdatedAt`) để từ chối nhanh nếu giá đã đổi/ngừng bán; (2) khóa `inventory_balances FOR UPDATE`, ghi `stock_reservations(status = 'ACTIVE', price_verification_status = 'PENDING_POST_CHECK', expected_price_snapshot = ..., reserve_operation_id = operationId)` và `operation_requests(PROCESSING)` — Order chưa được mở thanh toán và `issue` bị chặn khi còn `PENDING_POST_CHECK`; (3) **ngoài transaction, kiểm tra lại `batch-lookup` lần 2** rồi chốt trong TX3: nếu khớp và chưa hết hạn → `price_verification_status = 'VERIFIED'`, `operation_requests(SUCCEEDED)`, trả `200 ACTIVE` (**thời điểm chốt giá có hiệu lực theo `P15`**); nếu giá/trạng thái đổi trong cửa sổ bước 1→2 → lập tức giải phóng nội bộ phần giữ chưa thanh toán (`RELEASED`, `PRICE_MISMATCH_RELEASED`, `PRICE_CHANGED_CONCURRENTLY`) dưới khóa `FOR UPDATE` (chống giải phóng trùng) và trả `409 PRICE_CHANGED_BEFORE_RESERVE`; nếu crash/timeout giữa bước 2 và 3 → retry cùng `operationId` hoặc `ReservationExpiryScheduler` tiếp quản xác minh/tự nhả an toàn sau grace window ngắn để không giữ hàng vô hạn. Giá thay đổi **sau** lần đọc bước 3 và khi đã trả `200 VERIFIED` được tính là xảy ra sau thời điểm giữ thành công (`P15`), mọi retry cùng `operationId` trả nguyên kết quả lịch sử không định giá lại. Mọi endpoint nội bộ áp dụng ma trận quyền service (`F04`, `V3-03`); lỗi lệch dòng lúc `issue` dùng sealed outcome để commit `requires_reconciliation = true` trước khi trả `409` (`F13`). Không tự sửa code trong `services/order-service` hoặc Payment.

**Tech Stack:** Java 21, Spring Boot 4.1.1 (`webmvc`, `jdbc`, `scheduling`, `validation`), PostgreSQL 16 (`inventory_db`), Next.js 16.3.5 / React 19 / TypeScript 5 (`web/`).

**Spec:** [`docs/requirements/product-inventory-spec.md`](../requirements/product-inventory-spec.md) (§5 P15, §6 INV07–09, §7, §8, §9) · Phụ thuộc: Plan 04, Plan 05 + Chốt hợp đồng Order/POS & Payment.

## Global Constraints

- **Giữ toàn đơn nguyên tử (`FR-INV08`, `R01–R03`):** Không giữ một phần; nếu nhiều dòng lỗi (thiếu `A`, đang đếm, ngừng bán, đổi giá `P15`, sai đơn vị/scale), trả về **toàn bộ danh sách dòng lỗi** kèm `requestedQuantity`, `availableQuantity`, `currentSellingPrice` (khi đổi giá) và `reasonCode`.
- **Hạn giữ cố định 10 phút (`R05–R06`, `R09`):** `expires_at = reserved_at + 10 phút`; **không gia hạn thủ công**; retry cùng `operationId`/`requestKey` trả đúng `reservationId` và `expires_at` gốc (không dời hạn).
- **Giải phóng an toàn (`R07`, `R10–R11`):** Chỉ `order-service` (đã xác minh đóng thu an toàn) hoặc worker hết hạn của Inventory được nhả; bắt buộc lý do; không có nút nhả từ giao diện kho; nhả chỉ ghi `reservation_history` (`RELEASE`/`EXPIRE`), không tạo `RETURN_IN`, không đổi `S`.
- **Xuất bán toàn đơn (`FR-INV09`, `R12–R14`):** Bắt buộc bằng chứng thu (`paymentId`, `paidAt`), khớp 100% dòng đã giữ; giảm `S` và `R` cùng lượng trong 1 transaction (`A` giữ nguyên), ghi `COMMIT` và `SALE_OUT` từng dòng; retry cùng `operationId` trả cùng `stockOperationId` và `orderItemId → saleTransactionId`.
- **Phân biệt hai loại cảnh báo Chủ hộ (`F06`, `R15`, `R17`):**
  - `RECONCILIATION_OVERDUE` (`R15`): reservation vẫn `ACTIVE` + `requires_reconciliation = true` quá 5 phút sau `expires_at` mà chưa rõ thanh toán; chống trùng bằng `UNIQUE(tenant_id, alert_type, reference_id)`.
  - `LATE_PAYMENT_AFTER_RELEASE` (`R17`): đã nhả (`RELEASED`/`EXPIRED`) nhưng nhận báo thanh toán thành công muộn; cảnh báo ngay Chủ hộ, tuyệt đối không khôi phục giữ, giữ mới hay lấy hàng của đơn khác.
- **Quyền xem `R` (`R18`):** Chỉ trả `orderId`, `reservationId`, `quantity`, `reservedAt`, `expiresAt`, `status`, `requiresReconciliation` và `reservedTotal` khớp `R` cùng thời điểm (`REPEATABLE READ`); **cấm** trả tên khách, SĐT, số tiền, chi tiết thanh toán hay nút nhả.
- **Tách rõ kiểm chứng nội bộ vs liên service:** Mock `OrderPaymentReconciliationClient` chỉ chứng minh logic nội bộ Inventory; **không** tuyên bố hoàn tất end-to-end `FR-INV08`/`FR-INV09` cho tới khi chạy kiểm thử tích hợp thật với `order-service` và Payment.

## Review Focus

1. **Chốt giá `P15` & chống race condition khi giá đổi đúng giữa bước kiểm tra và giữ hàng (`F05`, `V2-07`, `P15`, `R01–R03`):**
   - *Giá đã đổi trước khi giữ:* Nháp có giá `10.000 đ`, Product đổi sang `12.000 đ` hoặc `DISCONTINUED` → bước 1 từ chối toàn đơn `409 PRICE_CHANGED_BEFORE_RESERVE` (kèm `currentSellingPrice = 12000`) / `PRODUCT_DISCONTINUED`, không tăng `R`.
   - *Giá đổi đúng trong khoảng giữa kiểm tra bước 1 và commit bước 2 (`V2-07`):* Bước 1 thấy `10.000 đ (v1)`, Product vừa commit `12.000 đ (v2)` ngay lúc Inventory ghi `ACTIVE`, bước 3 (post-commit fence trước khi trả `200`) phát hiện `v2 != v1` / `12000 != 10000` → Inventory lập tức giải phóng phần giữ chưa thanh toán (`RELEASE`, `PRICE_CHANGED_CONCURRENTLY`), trả `R` về `0` và trả `409 PRICE_CHANGED_BEFORE_RESERVE` (`currentSellingPrice = 12000`) để Order cập nhật nháp yêu cầu khách xác nhận lại.
   - *Giá đổi sau khi `reserve` đã trả `200 ACTIVE`:* Đơn đã giữ hợp lệ giữ nguyên giá chụp `12.000 đ` bên Sales; retry cùng `operationId` trả kết quả lịch sử không định giá lại, vẫn thanh toán và xuất bán bình thường (test ở Task 2 & Task 5).
2. **Bảo toàn `requires_reconciliation = true` và `reservation_reconciliations` khi `issue` bị lệch dòng (`F13`, `R12–R13`):** Payload `issue` có 1 dòng sai số lượng hoặc sản phẩm → store method `@Transactional` **commit** `requires_reconciliation = true`, ghi `reservation_reconciliations(ISSUE_MISMATCH)` + `reservation_history(RECONCILE)` và trả `IssueOutcome.MismatchRecorded`; service/controller sau đó trả HTTP `409 RESERVATION_LINE_MISMATCH` mà không rollback dữ liệu đối soát, `S`/`R` giữ nguyên (test ở Task 3 & Task 5).
3. **Cảnh báo `RECONCILIATION_OVERDUE` (`R15`, `F06`) vs `LATE_PAYMENT_AFTER_RELEASE` (`R17`) và chống trùng:** Quá hạn 5 phút vẫn `UNKNOWN` → tạo đúng 1 `inventory_alerts(RECONCILIATION_OVERDUE, reservation_id)` dù worker kiểm tra lặp mỗi 5 phút; thu muộn sau khi đã nhả → tạo ngay 1 `inventory_alerts(LATE_PAYMENT_AFTER_RELEASE, reservation_id)` mà không thay đổi `S`/`R` (test ở Task 4).
4. **Đua tranh chai cuối, đua `issue` vs `expire`, và đua `reserve` vs mở kiểm kê (`R01`, `R07`, `R12`):** Hai đơn tranh 1 chai cuối chỉ 1 đơn thắng (`S=R=1`); `issue` sau giờ hết hạn khi reservation vẫn `ACTIVE` khóa `stock_reservations FOR UPDATE` cạnh tranh với worker hết hạn → chỉ 1 kết quả hợp lệ, không nhả phần đã xuất; mở kiểm kê đồng thời với `reserve` chỉ 1 bên thắng (test ở Task 5).
5. **Xác thực service-to-service & phát sự kiện `RESERVATION_EXPIRED` qua Outbox (`F03`, `F04`):** `product-service` gọi `/internal/inventory/reservations` bị chặn `403`; `order-service` gọi `release`/`issue` với `orderId` hoặc `tenantId` không khớp `reservationId` bị chặn `404`/`409`; khi `expire` thành công ghi `outbox_events(RESERVATION_EXPIRED)` và `OutboxRelayScheduler` chuyển tới Order có retry backoff (test ở Task 4 & Task 5).

## Điểm chưa chốt cần phối hợp liên nhóm (KHÔNG tự quyết định thay)

- `[CẦN CHỐT - XN-ORDER-01 / 02 / 03]` Nhóm Order/POS xác nhận mở rộng 3 chữ ký trong `ManageOrderLifecycle.Inventory` (`reserve`, `release`, `issue`) theo bảng hợp đồng Task 1 và triển khai HTTP adapter thật trong `order-service`.
- `[CẦN CHỐT - XN-ORDER-04]` Nhóm Order/POS xác nhận: (a) gửi `expectedUnitPrice` (và `expectedProductVersion` nếu dùng) trong `reserve` để chốt giá `P15` và yêu cầu khách xác nhận lại khi nhận `409 PRICE_CHANGED_BEFORE_RESERVE`; (b) chuyển tính tiền dòng sang làm tròn `HALF_UP` đến đồng nguyên cho hàng `kg`/`lít` (thay `RoundingMode.UNNECESSARY` trong `EditDraftOrder.java`); (c) cơ chế dùng lại mã đơn hay tạo nháp mới cho luồng sửa sau cảnh báo `R04`.
- `[CẦN CHỐT - XN-ORDER-05]` Nhóm Order/POS xác nhận tích hợp POS: đếm ngược 10 phút & cảnh báo còn 2 phút (`R05–R06`), gọi `POST /internal/inventory/products/count-status` (`SC21`, `SC22`), hiện cảnh báo `R04` trước khi nhả sửa và trạng thái `PAID_PENDING_STOCK` + nút kiểm tra lại (`R14`).
- `[CẦN CHỐT - XN-PAY-01]` Nhóm Payment & Order xác nhận: (a) endpoint đóng thu/xác minh `verifyAndCloseUnpaid` phân biệt `CLOSED_UNPAID` / `PAID` / `UNKNOWN` (`R08`); (b) bằng chứng thu (`paymentId`, `paidAt`); (c) tần suất lịch `R15` (cấu hình được qua `application.yaml`, mặc định đề xuất ngay → mỗi 30s trong 5p → cảnh báo sau 5p → mỗi 5p); (d) caller được phép gọi `late-payment-alert` (`R17`).
- `[CẦN CHỐT - XN-DB-04B]` Review migration `infra/postgres/migrations/inventory_db/005_sales_reconciliation.sql` (cột `price_verification_status`, `expected_price_snapshot`, `reserve_operation_id` và bảng `reservation_reconciliations`).

---

## File Structure

- **Migration & Checks:**
  - Create: `infra/postgres/migrations/inventory_db/005_sales_reconciliation.sql`
  - Create: `infra/postgres/checks/verify_inventory_005.psql`
- **Backend (`services/inventory-service/src/main/java/com/ragpos/inventory_service/`):**
  - Create: `domain/model/ReservationStatus.java`, `ReleaseReasonCode.java`
  - Create: `application/port/out/ReservationStore.java`, `OrderPaymentReconciliationClient.java`, `OrderNotificationClient.java`
  - Create: `application/command/ReserveOrderStock.java` (`FR-INV08`, `P15`, `R01–R03`, `R05–R06`, `R09`)
  - Create: `application/command/ReleaseOrderReservation.java` (`FR-INV08`, `R04`, `R07`, `R10–R11`)
  - Create: `application/command/IssueOrderStock.java` (`FR-INV09`, `R12–R14`, `F13`)
  - Create: `application/command/ReconcileReservations.java` (`R07`, `R15`, `R16`, `R17`, `F06`)
  - Create: `application/query/QueryReservations.java` (`R16`, `R18`, `FR-INV07` tab Lịch sử giữ hàng)
  - Create: `adapter/out/persistence/JdbcReservationStore.java`
  - Create: `adapter/out/client/HttpOrderPaymentReconciliationClient.java`, `ReservationExpiredOutboxPublisher.java` (`OutboxEventPublisher` cho `RESERVATION_EXPIRED` — `F03`)
  - Create: `adapter/in/scheduler/ReservationExpiryScheduler.java` (`@Scheduled` quét hạn & đối soát theo cấu hình `R15`)
  - Create: `adapter/in/web/InternalSalesInventoryController.java` (ma trận quyền service `F04`)
  - Create: `adapter/in/web/ReservationController.java` (FE kho & Chủ hộ)
- **Frontend (`web/features/inventory/`):**
  - Create: `web/features/inventory/reservation-api.ts`
  - Create: `web/features/inventory/product-reservations-drawer.tsx` (chi tiết `R` khớp tổng, không lộ khách/tiền, không có nút nhả `R18`)
  - Create: `web/features/inventory/reconciliation-panel.tsx` (Chủ hộ xem đơn chờ đối soát & bấm "Kiểm tra lại" `R16`)
  - Modify: `web/features/inventory/balance-tab.tsx` (bấm vào `R > 0` mở `ProductReservationsDrawer`)
  - Modify: `web/features/inventory/ledger-tab.tsx` (thêm tab con "Lịch sử giữ hàng" theo `K18`)
  - Modify: `web/features/inventory/owner-alerts-bar.tsx` (hiển thị chi tiết `RECONCILIATION_OVERDUE` `R15` và `LATE_PAYMENT_AFTER_RELEASE` `R17`)
- **Tests:**
  - Create: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/ReserveReleaseIssueTest.java`
  - Create: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/ReconcileReservationsTest.java`
  - Create: `services/inventory-service/src/test/java/com/ragpos/inventory_service/adapter/in/web/ReservationControllersTest.java`
  - Create: `services/inventory-service/src/test/java/com/ragpos/inventory_service/ReservationPostgresIntegrationTest.java`

---

### Task 1: Migration `005_sales_reconciliation.sql` & Hợp đồng Internal Sales API (`F04`, `F05`)

**Files:**
- Create: `infra/postgres/migrations/inventory_db/005_sales_reconciliation.sql`
- Create: `infra/postgres/checks/verify_inventory_005.psql`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/domain/model/ReservationStatus.java`, `ReleaseReasonCode.java`

**Interfaces:**
- Produces (Internal Sales HTTP Contract — chờ chốt `XN-ORDER-01..04`, `XN-PAY-01`, bảo vệ bằng `InternalServiceAuthInterceptor` theo ma trận service chuẩn §1.6–1.7 của [00-overview-roadmap.md](00-overview-roadmap.md)):
  - `POST /internal/inventory/reservations` (chỉ `order-service`, `operation_type = RESERVE_ORDER`) — body `{ tenantId, orderId, operationId, items: [{ orderItemId, productId, quantity, unitCode, quantityScale, expectedUnitPrice, expectedProductVersion? }] }` → `200 { reservationId, orderId, status, priceVerificationStatus: "VERIFIED", expiresAt, items }` hoặc `409 ApiErrorResponse(lineErrors[{ orderItemId, productId, reasonCode, requestedQuantity, availableQuantity, currentSellingPrice, currentProductStatus }])`.
  - `POST /internal/inventory/reservations/{reservationId}/release` (chỉ `order-service`, `operation_type = RELEASE_RESERVATION`) — body `{ tenantId, orderId, requestKey, paymentClosedVerified, reasonCode, reasonDetail, actorUserId }` → `200 { reservationId, status, releasedAt }`.
  - `POST /internal/inventory/reservations/{reservationId}/issue` (chỉ `order-service`, `operation_type = ISSUE_ORDER`) — body `{ tenantId, orderId, operationId, paymentId, paidAt, items: [{ orderItemId, productId, quantity }] }` → `200 { stockOperationId, reservationId, committedAt, lineTransactions: [{ orderItemId, productId, saleTransactionId }] }` (từ chối `409 RESERVATION_NOT_VERIFIED` nếu reservation còn `PENDING_POST_CHECK`).
  - `POST /internal/inventory/reservations/{reservationId}/late-payment-alert` (`order-service` hoặc `payment-service` theo `XN-PAY-01`) — body `{ tenantId, orderId, paymentId, paidAt, note }` → `202 { alertId }` (*ngoại lệ `G3` có căn cứ `V3-03`:* chống trùng tự nhiên qua `UNIQUE(tenant_id, alert_type, reference_id)` trên `inventory_alerts`, không cần `operation_requests`).
  - `GET /internal/inventory/reservations/by-order/{orderId}?tenantId=...` (chỉ `order-service`) — tra kết quả giữ/nhả/xuất kèm `priceVerificationStatus` khi mất phản hồi (`G3`, `R09`, `R14`, `V3-06`).
  - **Mở rộng Internal Operation Lookup ở Phase 3 (`V3-03`):** bổ sung quyền trên `GET /internal/inventory/operations/{operationType}/{requestKey}?tenantId=...` riêng cho caller `order-service` và **chỉ giới hạn 3 loại `RESERVE_ORDER`, `RELEASE_RESERVATION`, `ISSUE_ORDER`** (không mở cho `INIT_ZERO_BALANCE`/`INITIAL_STOCK` hay các lệnh kho công khai).

- [x] **Step 1: Viết `005_sales_reconciliation.sql` và `verify_inventory_005.psql` (D12-04 Phương án A + D12-03 lease/fence)**
  - Preflight chặn (`RAISE EXCEPTION`) nếu còn `stock_reservations` trạng thái `ACTIVE` cũ chưa có bằng chứng P15.
  - Mở rộng `stock_reservations` (bảo toàn `NULL` cho bản ghi đã kết thúc cũ): `reserve_operation_id UUID`, `price_verification_status VARCHAR(30)` nullable với `CHECK (IS NULL OR IN ('PENDING_POST_CHECK','VERIFIED','PRICE_MISMATCH_RELEASED'))`, `stock_reservations_active_p15_chk` và `stock_reservations_committed_verified_chk NOT VALID` (`V3-06`), `expected_price_snapshot JSONB`, `issue_operation_id UUID`, `payment_id UUID`, `release_reason_code VARCHAR(40)`, `last_reconciliation_at TIMESTAMPTZ`, `next_reconciliation_at TIMESTAMPTZ`, `reconciliation_attempts INTEGER NOT NULL DEFAULT 0`, `reconciliation_alerted_at TIMESTAMPTZ`, cùng cột lease/fence (`reconciliation_lock_token`, `reconciliation_lock_owner`, `reconciliation_lock_expires_at`, `reconciliation_fence_version`, `last_reconciliation_outcome`).
  - Tạo `reservation_reconciliations(reconciliation_id UUID PK DEFAULT gen_random_uuid(), tenant_id UUID NOT NULL, reservation_id UUID NOT NULL, order_id UUID NOT NULL, trigger_type VARCHAR(30) NOT NULL CHECK IN ('EXPIRY_CHECK','MANUAL_RECHECK','ISSUE_MISMATCH','LATE_PAYMENT'), outcome VARCHAR(30) NOT NULL CHECK IN ('UNKNOWN','CLOSED_UNPAID','PAID_CONFIRMED','MISMATCH','LATE_PAYMENT_ALERTED'), detail TEXT, requested_by UUID, occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(), FOREIGN KEY (tenant_id, reservation_id, order_id) REFERENCES stock_reservations(tenant_id, reservation_id, order_id))`.
  - Trigger `BEFORE UPDATE OR DELETE ON reservation_history` từ chối sửa/xóa (`G4`).
  - `verify_inventory_005.psql` (`V2-04`, `V3-07`): chạy **ngay sau khi áp dụng `005_sales_reconciliation.sql` trên schema `004` (15 bảng)**, kiểm tra chính xác **16 bảng `public`** theo tên (15 bảng sau `004` + `reservation_reconciliations`), các cột đối soát & `price_verification_status`/`expected_price_snapshot` trên `stock_reservations`, trigger bất biến trên `reservation_history` và bản ghi `005_sales_reconciliation` trong `ragpos_meta.schema_migrations`.

- [ ] **Step 2: Implement `ReservationStatus` và `ReleaseReasonCode`** (`CUSTOMER_CHANGED_MIND`, `EDIT_ORDER_ITEMS`, `CANNOT_PAY`, `CASHIER_MISTAKE`, `OTHER`, `EXPIRED`, `SYSTEM_ERROR`, `PRICE_CHANGED_CONCURRENTLY`).

- [ ] **Step 3: Commit** (`feat(inventory): add migration 005 for sales reconciliation and immutable reservation history`)

---

### Task 2: Giữ hàng Toàn đơn 10 phút & Đối chiếu Chốt giá `P15` (`ReserveOrderStock`, `FR-INV08`)

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/port/out/ReservationStore.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/ReserveOrderStock.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcReservationStore.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/ReserveReleaseIssueTest.java`

**Interfaces:**
- Consumes: `ProductCatalogClient`, `ActiveCountLockChecker`, `OperationRequestSupport`, `Clock`.
- Produces: `ReserveOrderStock.execute(ReserveCommand cmd)` -> `ReservationResult`.

- [ ] **Step 1: Viết failing tests cho `ReserveOrderStock` trong `ReserveReleaseIssueTest`**

**Test Scenarios (TDD — RED → GREEN, phủ `P15`, `V2-07` & đủ 8 kịch bản `V3-06`):**
1. `rejectsEntireOrderWithAllLineErrorsForInsufficientStockActiveCountDiscontinuedOrPriceChanged`:
   - *Precondition:* 4 dòng gồm `[item1 thiếu A, item2 đang kiểm kê, item3 giá đổi 10000→12000, item4 đủ hàng]`.
   - *Action & Assertions:* `assertThrows(InventoryException.class)` với `status=409`, `assertEquals(3, ex.lineErrors().size())`, `lineError(item3)` có `code="PRICE_CHANGED_BEFORE_RESERVE"` và `currentSellingPrice=12000`; `R` tăng `0` ở cả 4 dòng.
2. `compensatesAndRejectsWhenPriceOrStatusChangesBetweenPreCheckAndReserveCommit` (`V2-07`, `V3-06 #4`):
   - *Precondition:* Stub `ProductCatalogClient.findByIds` trả `sellingPrice=10000, status=ACTIVE, version=1` ở bước 1 và `sellingPrice=12000, status=ACTIVE, version=2` ở bước 3.
   - *Action & Assertions:* `assertThrows(409, "PRICE_CHANGED_BEFORE_RESERVE")` với `currentSellingPrice=12000`, `operation_requests` đánh dấu `FAILED`, reservation chuyển `RELEASED` (`price_verification_status=PRICE_MISMATCH_RELEASED`, `PRICE_CHANGED_CONCURRENTLY`), và `inventory_balances.reserved_quantity` trở về `0`.
3. `recoversFromCrashOrProductTimeoutAfterStep2CommitAndHandlesExpiryDuringRecovery` (`V3-06 #1, #2, #3, #6, #7`):
   - *(a) Crash ngay sau bước 2 trước post-check + retry cùng `operationId` khi `PROCESSING`:* DB đã có `stock_reservations(ACTIVE, PENDING_POST_CHECK, expected_price_snapshot)` + `operation_requests(PROCESSING)`. Gọi `issue` lúc này bị chặn `409 RESERVATION_NOT_VERIFIED`; retry `reserve` cùng `operationId` tiếp quản bước 3 từ `expected_price_snapshot`, Product trả khớp → chuyển `VERIFIED` + `SUCCEEDED` trả `200`, `R` chỉ tăng 1 lần.
   - *(b) Product timeout trong post-check:* Bước 3 ném `503 PRODUCT_SERVICE_UNAVAILABLE` (`TRANSIENT_OR_UNCERTAIN`), giữ `PROCESSING` + `PENDING_POST_CHECK` để retry hoặc sweeper xử lý; khi vượt grace window (30s) vẫn không liên hệ được Product → `ReservationExpiryScheduler` tự giải phóng an toàn (`RELEASED`, `SYSTEM_ERROR`, `R` về `0`), không giữ hàng vô hạn.
   - *(c) Reservation hết hạn đúng trong quá trình phục hồi:* Bước 3 hoàn tất sau `expires_at` → khóa `FOR UPDATE`, chuyển `EXPIRED` + `operation_requests(FAILED)`, trả `409 RESERVATION_EXPIRED_DURING_VERIFICATION`, `R` về `0`.
   - *(d) Compensation và retry chạy đồng thời:* 2 luồng cùng xử lý 1 bản ghi `PENDING_POST_CHECK` khóa `stock_reservations FOR UPDATE` và kiểm tra `status = 'ACTIVE'` trước khi giảm `R` → `R` chỉ bị trừ đúng 1 lần (không bao giờ âm hoặc giảm 2 lần).
4. `treatsPostFinalReadPriceChangeAsAfterLockAndReplaysSucceededWithoutRepricing` (`V3-06 #5, #8`):
   - *Action & Assertions:* Bước 3 đọc khớp `10000`, chốt `VERIFIED` + `SUCCEEDED` trả `200` lúc `09:00` (`expiresAt=09:10`); lúc `09:00:00.005` (ngay sau lần đọc cuối) Product cập nhật giá sang `15000` và `DISCONTINUED` → đơn đã giữ giữ nguyên `ACTIVE/VERIFIED` (`P15`, giá đổi sau khi giữ thành công không ảnh hưởng đơn đã giữ); retry lúc `09:08` cùng `operationId` & payload → trả đúng `reservationId` cũ và `expiresAt=09:10`, không gọi lại `ProductCatalogClient`, không định giá lại; gửi `operationId` khác cho cùng `orderId` đang `ACTIVE` → `assertThrows(409, "ACTIVE_RESERVATION_EXISTS")`.
   - *RED:* Fail assertion nghiệp vụ trước khi implement `ReserveOrderStock`.

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=ReserveReleaseIssueTest`
Expected: FAIL.

- [ ] **Step 3: Implement `ReserveOrderStock` và `JdbcReservationStore.reserve(...)`**
  - **Bước 0 (Replay hoặc tiếp quản `PROCESSING` sau crash `V3-06`):**
    - Nếu `operation_requests` đã `SUCCEEDED` với cùng `request_hash` → trả ngay kết quả lịch sử (`reservationId`, `expiresAt`), **không** gọi Product và không định giá lại (`P15`).
    - Nếu đã `FAILED` với cùng `request_hash` → trả nguyên mã lỗi lịch sử; khác `request_hash` → `409 IDEMPOTENCY_CONFLICT` (`rejectionClass = IDEMPOTENCY_CONFLICT`).
    - Nếu đang `PROCESSING` với cùng `request_hash` và có bản ghi `stock_reservations(PENDING_POST_CHECK)` → nhảy thẳng vào **Bước 3** dùng `expected_price_snapshot` đã lưu để tiếp quản xác minh (serialized bằng `SELECT ... FROM stock_reservations FOR UPDATE` ở TX3).
  - **Bước 1 (Pre-check live Product):** Gọi `ProductCatalogClient.findByIds(tenantId, productIds)` đọc live `status`, `unitCode`, `quantityScale`, `sellingPrice`, `version`; gom mọi lỗi sai đơn vị/scale, ngừng bán hoặc `sellingPrice != expectedUnitPrice` (hoặc `expectedProductVersion != null && version != expectedProductVersion`).
  - **Bước 2 (Local TX khóa tồn & ghi `PENDING_POST_CHECK`):** Khóa `inventory_balances ... FOR UPDATE` theo `productId ASC`, kiểm tra `ActiveCountLockChecker` và `A >= quantity` cho mọi dòng; nếu có bất kỳ dòng lỗi nào trả toàn bộ `lineErrors` không giữ dòng nào; nếu đủ, ghi `stock_reservations(status = 'ACTIVE', price_verification_status = 'PENDING_POST_CHECK', expected_price_snapshot = ..., reserve_operation_id = operationId)`, `stock_reservation_items`, `reservation_history(RESERVE)` và giữ `operation_requests(PROCESSING)`. Commit TX2. *(Order chưa nhận `200`, không được mở thanh toán; `IssueOrderStock` chặn mọi `PENDING_POST_CHECK`.)*
  - **Bước 3 (Post-check ngoài TX & chốt trong TX3 — `V2-07`, `V3-06`):**
    - Gọi `ProductCatalogClient.findByIds` kiểm tra lại `sellingPrice`, `status`, `version` so với `expected_price_snapshot`.
    - Nếu Product timeout/`5xx` → trả `503 PRODUCT_SERVICE_UNAVAILABLE` (`TRANSIENT_OR_UNCERTAIN`), giữ `PROCESSING` + `PENDING_POST_CHECK` để Order retry cùng `operationId` hoặc `ReservationExpiryScheduler` quét phục hồi (quá 15s thử post-check lại; quá 30s hoặc quá `expires_at` thì tự giải phóng an toàn dưới khóa `FOR UPDATE` chỉ khi `status = 'ACTIVE'` vì Order chưa từng nhận `200` để thu tiền).
    - Trong TX3 (khóa `stock_reservations FOR UPDATE`): kiểm tra lại `status = 'ACTIVE'` và `price_verification_status = 'PENDING_POST_CHECK'` (chống bù/nhả trùng nếu worker đã xử lý xong). Nếu đã quá `expires_at` → chuyển `EXPIRED`, giảm `R` 1 lần, ghi `operation_requests(FAILED)`, trả `409 RESERVATION_EXPIRED_DURING_VERIFICATION`. Nếu giá/trạng thái lệch → chuyển `RELEASED` (`PRICE_MISMATCH_RELEASED`, `PRICE_CHANGED_CONCURRENTLY`), giảm `R` 1 lần, ghi `reservation_history(RELEASE)` + `operation_requests(FAILED)`, trả `409 PRICE_CHANGED_BEFORE_RESERVE`. Nếu khớp → chuyển `price_verification_status = 'VERIFIED'`, `operation_requests(SUCCEEDED)`, trả `200 ACTIVE`.
  - **Ranh giới bảo đảm trung thực theo `P15` (`V3-06B`):**
    - *Không tuyên bố distributed atomicity giữa `product_db` và `inventory_db`.*
    - *Bảo đảm nội bộ Inventory:* mọi đổi giá trước Bước 1 hoặc trong cửa sổ khóa Bước 2 đều bị chặn và tự giải phóng trước khi trả `200`; không rò rỉ giữ hàng vô hạn khi crash giữa Bước 2 và 3; không định giá lại khi replay.
    - *Cửa sổ lý thuyết sau lần đọc Bước 3:* đổi giá xảy ra sau thời điểm đọc Bước 3 (mili-giây) được coi là xảy ra sau khi giữ hàng thành công theo `P15`. Nếu nhóm Order/Product cần mức đồng bộ chặt hơn nữa, ghi nhận là contract mở tại `XN-ORDER-04` (không tự thêm 2PC/broker và không chặn Phase 1).

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=ReserveReleaseIssueTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(inventory): implement atomic 10-minute reservation with P15 live price/status check`)

---

### Task 3: Giải phóng An toàn & Xuất bán Toàn đơn Commit-Safe Mismatch (`ReleaseOrderReservation`, `IssueOrderStock`, `F13`)

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/ReleaseOrderReservation.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/IssueOrderStock.java`
- Modify: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcReservationStore.java`
- Modify: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/ReserveReleaseIssueTest.java`

**Interfaces:**
- Produces:
  - `ReleaseOrderReservation.execute(ReleaseCommand cmd)` -> `ReleaseResult(UUID reservationId, ReservationStatus status, Instant releasedAt)`.
  - `sealed interface IssueOutcome permits IssueOutcome.Committed, IssueOutcome.MismatchRecorded` (store method `@Transactional` **commit** `requires_reconciliation = true` + `reservation_reconciliations(ISSUE_MISMATCH)` + `reservation_history(RECONCILE)` và trả `IssueOutcome.MismatchRecorded`; `IssueOrderStock.execute(...)` bên ngoài transaction ném `409 RESERVATION_LINE_MISMATCH` mà không rollback dữ liệu đối soát — `F13`).
  - `IssueOrderStock.execute(IssueCommand cmd)` -> `IssueResult(UUID stockOperationId, UUID reservationId, Instant committedAt, Map<UUID, UUID> orderItemToSaleTxId)`.

- [ ] **Step 1: Thêm failing tests cho `release` và `issue` vào `ReserveReleaseIssueTest`**

**Test Scenarios (TDD — RED → GREEN):**
1. `releasesIdempotentlyOnlyWhenPaymentClosedAndBlocksCommittedOrMismatchedOrder`:
   - *Action & Assertions:* (a) `paymentClosedVerified=false` hoặc `reason` trắng → `assertThrows(400/409)`, `R` không đổi; (b) `release` hợp lệ → `status=RELEASED`, giảm `R` 1 lần, ghi `reservation_history(RELEASE)`, `0` `RETURN_IN`, gọi lại lần 2 trả idempotent không giảm `R` thêm; (c) `release` trên `COMMITTED` → `assertThrows(409, "RESERVATION_ALREADY_COMMITTED")`; (d) `tenantId` hoặc `orderId` không khớp → `assertThrows(404/409)`.
2. `commitsSalesStockEvenAfterExpiryWhileActiveAndPersistsMismatchWithoutRollback`:
   - *Action & Assertions:* (a) Thiếu `paymentId`/`paidAt` → `assertThrows(400)`; (b) 1 dòng lệch số lượng/product → store trả `IssueOutcome.MismatchRecorded` (commit `requires_reconciliation=true`), service ném `409 RESERVATION_LINE_MISMATCH`, `S`/`R` không đổi; (c) `issue` hợp lệ lúc `09:12` (quá hạn `09:10` nhưng vẫn `ACTIVE`) với `S=10, R=3, qty=3` → `S=7, R=0, A=7`, ghi `COMMIT` + `SALE_OUT`, trả `stockOperationId` và `orderItemToSaleTxId`; retry cùng `operationId` trả nguyên ID cũ.
   - *RED:* Fail do chưa có `ReleaseOrderReservation` và `IssueOrderStock`.

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=ReserveReleaseIssueTest`
Expected: FAIL.

- [ ] **Step 3: Implement `ReleaseOrderReservation` và `IssueOrderStock`**

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=ReserveReleaseIssueTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(inventory): implement safe reservation release and commit-safe issue`)

---

### Task 4: Hết hạn, Đối soát `R15` (`RECONCILIATION_OVERDUE`), Outbox `RESERVATION_EXPIRED` & Thu muộn `R17`

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/port/out/OrderPaymentReconciliationClient.java`, `OrderNotificationClient.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/client/HttpOrderPaymentReconciliationClient.java`, `ReservationExpiredOutboxPublisher.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/ReconcileReservations.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/scheduler/ReservationExpiryScheduler.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/ReconcileReservationsTest.java`

**Interfaces:**
- Consumes: `ReservationStore`, `AlertStore`, `OutboxStore` (từ Plan 02 Task 8), `Clock`.
- Produces:
  - `OrderPaymentReconciliationClient.verifyAndCloseUnpaid(UUID tenantId, UUID orderId, UUID reservationId)` -> `VerificationOutcome` (`CLOSED_UNPAID`, `PAID`, `UNKNOWN`).
  - `ReservationExpiredOutboxPublisher` implements `OutboxEventPublisher` cho `eventType = "RESERVATION_EXPIRED"` (chuyển kết quả hết hạn sang `order-service` kèm `eventId` & `reservationId` để Order xử lý idempotent — `F03`).
  - `ReconcileReservations.processDueReservations(Instant now)` -> `int`.
  - `ReconcileReservations.manualRecheck(UUID tenantId, UUID actorId, UUID reservationId)` -> `ReconciliationStatusView` (`OWNER`, `R16`).
  - `ReconcileReservations.recordLatePaymentAfterRelease(LatePaymentCommand cmd)` -> `UUID alertId` (`R17`).

- [ ] **Step 1: Viết failing tests trong `ReconcileReservationsTest`**

**Test Scenarios (TDD — RED → GREEN):**
1. `expiresAndQueuesOutboxWhenPaymentVerifiedClosedUnpaid`: lúc `09:10`, outcome `CLOSED_UNPAID` → `status=EXPIRED`, giảm `R` 1 lần, ghi `reservation_history(EXPIRE)` và `outbox_events(RESERVATION_EXPIRED)`.
2. `keepsActiveAndCreatesSingleDedupedR15AlertAfterFiveMinutesWhenUnknown`: lúc `09:10`, outcome `UNKNOWN` → giữ `ACTIVE` & `R`, `requires_reconciliation=true`, `next_reconciliation_at=09:10:30`, `0` alert; lúc `09:15:01` vẫn `UNKNOWN` → tạo đúng `1` `inventory_alerts(RECONCILIATION_OVERDUE, reservationId)`, đặt `next_reconciliation_at=+5m`; lúc `09:20:01` vẫn `UNKNOWN` → không tạo alert trùng (tổng vẫn `1`).
3. `keepsActiveWhenPaidAndCreatesImmediateR17AlertOnLatePaymentAfterRelease`: lúc `09:10`, outcome `PAID` → không nhả, giữ `ACTIVE + requires_reconciliation=true`; báo thu muộn trên reservation đã `RELEASED`/`EXPIRED` → tạo ngay `1` `inventory_alerts(LATE_PAYMENT_AFTER_RELEASE, reservationId)`, `S` và `R` không thay đổi.
   - *RED:* Fail do chưa có `ReconcileReservations`.

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=ReconcileReservationsTest`
Expected: FAIL.

- [ ] **Step 3: Implement `OrderPaymentReconciliationClient`, `ReservationExpiredOutboxPublisher`, `ReconcileReservations`, `ReservationExpiryScheduler`**

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=ReconcileReservationsTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(inventory): implement expiry, R15 overdue alerts, RESERVATION_EXPIRED outbox, and R17 alert`)

---

### Task 5: Query Chi tiết `R` (`R18`), Lịch sử giữ hàng (`FR-INV07`), Controllers & Postgres Integration Tests

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/query/QueryReservations.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/web/InternalSalesInventoryController.java`, `ReservationController.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/adapter/in/web/ReservationControllersTest.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/ReservationPostgresIntegrationTest.java`

**Interfaces:**
- Produces (Public REST):
  - `GET /api/inventory/balances/{productId}/reservations` (`inventory.read`, `@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)`) -> `ProductReservationsView(UUID productId, BigDecimal reservedTotal, Instant snapshotAt, List<ActiveReservationLine> lines)` — **không** có trường khách hàng, SĐT, tiền hay nút nhả (`R18`).
  - `GET /api/inventory/ledger/reservations` (`inventory.history.read`) — lọc `from`, `to`, `productId`, `orderId`, `action`, `page`, `size`.
  - `GET /api/inventory/reconciliations` & `POST /api/inventory/reconciliations/{reservationId}/recheck` (`OWNER`, `Idempotency-Key`, `operation_type = RECHECK_RESERVATION` — chống ghi trùng dòng `reservation_reconciliations` khi timeout/bấm đúp theo `V3-03`, `R16`).

- [ ] **Step 1: Viết failing tests trong `ReservationControllersTest` và `ReservationPostgresIntegrationTest`**
  - `ReservationControllersTest`:
    - `product-service` gọi `/internal/inventory/reservations` hoặc `/internal/inventory/operations/RESERVE_ORDER/{k}` → `403`; `order-service` gọi đúng 3 loại `RESERVE_ORDER`/`RELEASE_RESERVATION`/`ISSUE_ORDER` → `200`, nhưng `order-service` tra `INITIAL_STOCK` hoặc `STOCK_IN` → `403` (`V3-03`).
    - `GET /api/inventory/balances/{id}/reservations` với `inventory.read` → `200`, xác nhận JSON không chứa `customer`, `phone`, `amount`, `payment` và không có route release công khai cho kho.
    - `WAREHOUSE_STAFF` gọi `GET /api/inventory/reconciliations` hoặc tra `RECHECK_RESERVATION` → `403`; `OWNER` → `200`.
  - `ReservationPostgresIntegrationTest` (`INVENTORY_TEST_JDBC_URL`):
    - **Test DB đúng trình tự Phase 3 (`F20`, `V2-04`, `V3-07`):** DB sạch áp dụng tuần tự baseline (11) → `002` (14) → `003` (14) → `004` (15) → `005` → `verify_inventory_005.psql` (16 bảng); chạy `005` trên DB đã có `stock_reservations`/`reservation_history` cũ; chạy lại `005` lần 2.
    - **Test F13 (commit-safe issue mismatch):** gọi `issue` với dòng lệch → nhận `409 RESERVATION_LINE_MISMATCH` VÀ truy vấn mới trong PostgreSQL xác nhận `stock_reservations.requires_reconciliation = true` + 1 dòng trong `reservation_reconciliations(ISSUE_MISMATCH)` đã được commit, `S`/`R` giữ nguyên!
    - **Test concurrency & `V2-07` / `V3-06`:** 2 thread tranh 1 chai cuối; đua `issue` vs `expire`; đua `reserve` vs mở phiên kiểm kê (chỉ 1 bên thắng); trigger chặn `UPDATE`/`DELETE` trên `reservation_history`; thay đổi giá/ngừng bán đúng trong cửa sổ giữa bước 1 và bước 2 (`V2-07` → bù giải phóng tức thời, `R` về `0`, trả `409`); crash sau bước 2 để lại `PENDING_POST_CHECK` + 2 thread retry/compensation chạy đồng thời (`V3-06` → khóa `FOR UPDATE`, `R` chỉ bị giảm tối đa 1 lần, không âm).

- [ ] **Step 2: Chạy tests xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=ReservationControllersTest`
Expected: FAIL.

- [ ] **Step 3: Implement `QueryReservations`, `InternalSalesInventoryController`, `ReservationController`**

- [ ] **Step 4: Chạy verify BE**

Run: `bash ./mvnw -B verify` (từ `services/inventory-service`)
Expected: `BUILD SUCCESS`.
Khi có PostgreSQL local: chạy thêm với `INVENTORY_TEST_JDBC_URL` và `verify_inventory_005.psql`.

- [ ] **Step 5: Commit** (`feat(inventory): expose internal sales reservation APIs, R-detail, and Postgres tests`)

---

### Task 6: Frontend Kho — Chi tiết `R` (`R18`), Tab Lịch sử giữ hàng (`K18`) & Đối soát Chủ hộ (`R16`, `F06`)

**Files:**
- Create: `web/features/inventory/reservation-api.ts`
- Create: `web/features/inventory/product-reservations-drawer.tsx`
- Create: `web/features/inventory/reconciliation-panel.tsx`
- Modify: `web/features/inventory/balance-tab.tsx`
- Modify: `web/features/inventory/ledger-tab.tsx`
- Modify: `web/features/inventory/owner-alerts-bar.tsx`

**Interfaces:**
- Consumes: `GET /api/inventory/balances/{productId}/reservations`, `GET /api/inventory/ledger/reservations`, `GET /api/inventory/reconciliations`, `POST /api/inventory/reconciliations/{reservationId}/recheck`.

- [ ] **Step 1: Implement `reservation-api.ts`, `product-reservations-drawer.tsx`, `reconciliation-panel.tsx` và nối vào `balance-tab.tsx`, `ledger-tab.tsx`, `owner-alerts-bar.tsx`**
  - `product-reservations-drawer.tsx`: bấm vào cột `R` (`R > 0`) mở drawer hiển thị mã đơn, lượng giữ, thời điểm giữ, hạn gốc, trạng thái (`Đang giữ` / `Chờ đối soát`) và tổng khớp `R`; **không** có thông tin khách/tiền và **không** có nút giải phóng (`R18`).
  - `ledger-tab.tsx`: có 2 tab con "Biến động tồn kho" (sổ S) và "Lịch sử giữ hàng" (sổ R) theo `K18`; lọc theo mã đơn thấy cả giữ hàng lẫn `SALE_OUT` tách biệt (`FR-INV07`).
  - `reconciliation-panel.tsx`: chỉ hiện cho `OWNER` (`R16`), hiển thị danh sách chờ đối soát và nút "Kiểm tra lại".
  - `owner-alerts-bar.tsx`: hiển thị phân biệt rõ `RECONCILIATION_OVERDUE` (`R15`) và `LATE_PAYMENT_AFTER_RELEASE` (`R17`).
  - Component test cases (chạy khi chốt `XN-FE-TEST`):
    - *Case 6A:* Render `ProductReservationsDrawer` cho `WAREHOUSE_STAFF` → hiển thị tổng khớp `R`, không render nút "Giải phóng" và không hiển thị dữ liệu khách/tiền.

- [ ] **Step 2: Chạy toàn bộ checks FE**

Run: `node --experimental-strip-types --test web/tests/*.test.mts && npm --prefix web run lint && npm --prefix web run build`
Expected: Tất cả PASS.

- [ ] **Step 3: Commit** (`feat(web): add R breakdown drawer, reservation history tab, and owner reconciliation UI`)

---

## Acceptance Criteria & Verification

- [ ] **Điều kiện nghiệm thu liên service (KHÔNG đánh dấu hoàn tất chỉ bằng mock):** Sau khi nhóm Order/POS & Payment chốt `XN-ORDER-01..05`, `XN-PAY-01` và nối HTTP adapter thật, chạy kiểm thử tích hợp end-to-end 3 service (Product + Inventory + Order/Payment) phủ toàn bộ `AC-R01..R18`. (*Pending external integration*).

### Biên bản tự kiểm tra đợt 15 · 18/12/2026

[Contract và 7 luồng tích hợp](../sales-payment/TUAN_INVENTORY.md). PG là ReservationPostgresIntegrationTest, HTTP là HttpOrderPaymentReconciliationClientTest với server giả, UI là reservation-ui và reservation-contract. Cột trạng thái chỉ phản ánh phạm vi đã chạy. Không thay cho review độc lập.

| ID | Implementation | Test | Còn thiếu | Owner | Trạng thái |
|---|---|---|---|---|---|
|Task 1|005 và InternalSalesInventoryController|verify_inventory_005, PG, MockMvc|Rollout|Inventory/DB|PG|
|Task 2|ReserveOrderStock|PG d12_05And08|Order gửi version|Inventory/Order|PG|
|Task 3|IssueOrderStock, release|PG d14Concurrent|Đóng thu nguyên tử|Inventory/Payment|PG|
|Task 4|ReconcileReservations|PG d14Remote, HTTP|Receiver thật|Inventory/Order|Mock|
|Task 5|QueryReservations|ReservationControllersTest, PG|Gateway|Inventory|Nội bộ|
|Task 6|reconciliation-panel.tsx|UI|Live lại với Auth và AppShell|FE|Vitest|
|R01|Query tồn nháp|PG last bottle|POS giữ dòng nháp|Order|Chờ POS|
|R02|ReserveOrderStock|PG last bottle|Thời điểm POS xác nhận|Order/Inventory|PG|
|R03|holdStockPendingPostCheck|PG reversed order và count|Client xử lý lỗi dòng|Inventory|PG|
|R04|release trước sửa|ReserveReleaseIssueTest|Cảnh báo mất giữ|Order|Chờ POS|
|R05|RESERVE history|PG reserve|Đối chiếu Sales|Inventory|PG|
|R06|TTL 10 phút|PG d12_05And08|Đồng hồ POS|Inventory/Order|PG|
|R07|expireFromReconciliation|PG issue vs expiry|Khóa thu thật|Order/Payment|Mock|
|R08|paymentClosedVerified|ReserveReleaseIssueTest|Lần thu trước thất bại chắc chắn|Payment|Chờ ngoài|
|R09|expiresAt cố định|PG d12_02And07|Cảnh báo 2 phút|Order|Chờ POS|
|R10|InternalServiceAuthInterceptor|ReservationControllersTest|Credential thật|Auth/Order|Mock|
|R11|ReleaseOrderReservation|PG d14LateHttp|Chứng minh đóng thu|Order|PG|
|R12|issue toàn đơn|PG d14Concurrent|PAID_PENDING_STOCK|Order/Inventory|PG|
|R13|SALE_OUT và operation_requests|PG duplicate issue|Hoàn tất và biên nhận|Order|PG|
|R14|replay issue|ReserveReleaseIssueTest|Thông báo, retry POS|Order|Chờ POS|
|R15|recordUnknownLocked|ReconcileReservationsTest, PG|Chốt lịch|Inventory/Payment|Mock|
|R16|manualRecheck|PG d12_02And07, UI|XN-AUTH|Inventory/Auth|Mock|
|R17|recordLatePaymentAfterRelease|PG R15R16R17|Báo thu muộn thật|Payment/Order|PG|
|R18|QueryReservations|UI, MockMvc|AppShell|Inventory FE|Vitest|
|P15|pre/post-check, compensation|PG d12_05And08|Order xác nhận lại|Product/Order|PG|
|K18|reservation_history|PG immutable, UI|Live FE|Inventory|PG|
|D12-01|detectMismatch|PG d12_01|Review|Inventory|PG|
|D12-02|beginOrReplayRecheck|PG d12_02And07|Review|Inventory|PG|
|D12-03|lease/fence|PG d14LateHttp|Review D14-01|Inventory|Chờ review|
|D12-04|005 preflight A|test_inventory_005_upgrade.ps1|Rollout|DB|PG|
|D12-05|finalizeVerified|PG pg_blocking_pids|Review|Inventory|PG|
|D12-06|checkpoint, attemptId|PG crash, HTTP|Replay thật|Order/Inventory|Chờ ngoài|
|D12-07|queue terminal|PG d12_02And07|Review|Inventory|PG|
|D12-08|LineError|MockMvc, PG d12_05And08|POS|Inventory|PG|
|D12-09|UI recheck và contract|UI|Nghiệm thu độc lập|FE|Chờ review|
|D14-01|requireCheckpoint|PG d14LateHttp|Review|Inventory|PG|
|D14-02|release và PAID_CONFIRMED|PG d14Concurrent|Race trước khi biết PAID|Order/Payment|PG|
|D14-03|attemptId, Idempotency-Key|PG d14Crash, d14Remote, HTTP|Atomic close|Order/Payment|Mock|
|D14-04|ReservationPostgresIntegrationTest|PG, latch và barrier|Chạy với Payment thật|Inventory|Nội bộ|
|D14-05|script clone 004|A–H dưới đây|Rollout|DB|PG|
|D14-06|f7bd164 và nhánh Phase 3|git cherry, merge-tree|PR, CI, 4 conflict|Nhóm|Bị chặn|
|D14-07|Plan 06, roadmap, contract|Kiểm tra diff|Review độc lập|Inventory|Cập nhật|

### Kết quả chạy lại

- JDK 22, Maven wrapper, PostgreSQL 17.10 riêng trên loopback. Đặt PRODUCT_TEST_JDBC_URL và INVENTORY_TEST_JDBC_URL vào DB fixture tương ứng trước khi chạy `./mvnw.cmd -o test` tại từng service. Phase 2 trên main mới cần build module sẵn có bằng `./mvnw.cmd -f ../ragpos-common/pom.xml install` từ inventory-service. Product 61, Inventory Phase 2 103 (52 integration PostgreSQL tính cả Product). Phase 3 Product 61, Inventory 89 (45 integration PostgreSQL tính cả Product). Không skip. Không cộng hai lần suite Product. Phase 2 vẫn có log scheduler trên H2 trống. Phase 3 tắt hai scheduler trong context và OpenAPI test H2, các test PostgreSQL gọi nghiệp vụ trực tiếp.
- A đạt trên database mới với `psql -X -v ON_ERROR_STOP=1 -d postgres -f bootstrap.psql` từ infra/postgres. Chạy lần lượt từng migration Product 002–003, Inventory 002–005 bằng `psql -X -v ON_ERROR_STOP=1 -d DB -f FILE -f checks/verify_SERVICE_NNN.psql` đúng phiên bản. Trước 005 tạo clone rỗng bằng `createdb -T inventory_db -O ragpos_inventory_app upgrade15`. Smoke post-004 trên bản sao riêng 11 assertions, post-005 6 assertions, rollback.
- `./infra/postgres/checks/test_inventory_005_upgrade.ps1 -Port 56215` từ repo với cluster riêng đã có template upgrade15. B nâng cấp khi hết ACTIVE đạt. C từ chối ACTIVE đúng XN-DB-05. D snapshot không đổi, không có marker/tables và cột được kiểm tra, ledger và history rỗng. E xử lý fixture rồi nâng cấp đạt. F giữ RELEASED/EXPIRED/COMMITTED, không gán VERIFIED. G chạy lại thành công. H từ chối ACTIVE thiếu trạng thái P15. Constraint kiểm tra trạng thái, việc xác minh giá thật thuộc application.
- Trong web cả hai nhánh chạy `node --test tests/*.test.mts` (35), `npx --no-install vitest run` (52, tập test khác nhau), `npx --no-install tsc --noEmit`, `npx --no-install eslint .`, `npm run build`. Phase 2 đã bổ sung package có sẵn trong lockfile vào node_modules cục bộ. Live FE–BE qua Auth double là bằng chứng cũ đợt 14, chưa chạy lại đợt 15. XN-AUTH, XN-ORDER, XN-PAY, Gateway, AppShell, lịch R15, rollout 005 và independent review còn mở.
- Phase 2 đồng bộ main 9a55133 bằng f7bd164, giữ responsive và theme. Phase 3 giữ merge-base ebf3140. Bốn conflict add/add với Phase 2 mới gồm ReservationExpiryScheduler, JdbcReservationStore, ReservationStore và ReservationPostgresIntegrationTest. Cần chốt contract trước khi tích hợp. Chưa xác minh PR hoặc CI qua tài khoản GitHub. Chưa bắt đầu Plan 07.

### Đợt 16 · Kết quả sau hợp nhất

Base f7bd164, main 9a55133, checkpoint 01b6cd8. Một JdbcReservationStore, một ReservationExpiryScheduler, hai contract HTTP được phân tuyến theo header. Giữ API guarantee cho QR và cash, không gia hạn TTL. Chỉ CLOSED_UNPAID của verify-and-close-unpaid cho phép worker nhả. Không dùng GET payment-state làm bằng chứng đóng thu. [Chi tiết thay đổi client và rollout](../sales-payment/TUAN_INVENTORY.md).

| Phạm vi | Bằng chứng | Còn mở |
|---|---|---|
| D15-01, Task 1–3 | Hợp nhất 4 conflict, Spring khởi động, kiểm tra hai controller qua HTTP | Order cần bổ sung DTO trước rollout |
| D15-02, R01–R14, P15, F13 | OrderReservationPostgresIntegrationTest và ReservationPostgresIntegrationTest kiểm tra TTL 10 phút, QR, cash, mismatch, ledger và hồi phục | Chống thu trùng, khóa thu phía Payment |
| D15-03 | PostgreSQL 17 riêng, bootstrap, Product 002–003, Inventory 002–005 và verify từng bước, clone 004, test_inventory_005_upgrade.ps1, smoke post-005. Writer mới qua test PG | Không chạy writer cũ sau 005 |
| D15-04, Task 4–5, R15–R18, K18 | Header tenant, checkpoint, manual, R17 replay, by-order và outbox v1. Lịch khi hết hạn, 30 giây trong 5 phút đầu rồi cảnh báo một lần và 5 phút/lượt | Chưa xác minh Order đánh giá lại UNKNOWN với key cố định. Giữ key theo attempt, close và callback mặc định tắt |
| D15-05, Plan 01–06, D12–D14 | Maven wrapper -o package, Product 61 và Inventory 132, gồm 66 test PG, không bỏ qua. Node 35, Vitest 59, tsc --noEmit, eslint và next build đạt | Không suy ra E2E từ test double |
| D15-06 | Phase 2 và Phase 3 có chung base f7bd164, không còn conflict với main đã fetch | GitHub API 404, thiếu gh, PR và CI chưa xác minh |
| D15-07, Task 6 | Chromium 1440 và 390 px trên /inventory, Next proxy, Product, Inventory và PostgreSQL thật với Auth double. Tạo sản phẩm, kiểm kê giảm 2, PENDING, approve actor khác, count-status trước và sau | Không thử toàn bộ thao tác qua click hoặc chạy POS thật |

Các tình huống tích hợp đã chạy

1. Payment thắng khi expiry đang gọi HTTP và đóng thu thắng trước guarantee. Hai test PG dùng remote giả, kiểm tra cả ledger và outbox.
2. Đóng thu rồi mất response. HTTP server giả kiểm tra header và transport. PG mô phỏng replay cùng key và một quyết định đóng.
3. Mất phản hồi issue. Retry commit cùng payload trong test PG. Smoke gọi commit rồi issue cùng operationId và by-order cho cùng stockOperationId và saleTransactionId.
4. Guarantee, PROCESSING và delayed release. HTTP mock ánh xạ PROCESSING sang UNKNOWN, PG kiểm tra chặn release, smoke xác nhận 409. Các lớp được thử riêng.
5. Giá trước giữ sai. Smoke Product/Inventory trả 409 PRICE_CHANGED_BEFORE_RESERVE với currentSellingPrice, sau đó giữ thành công khi giá đúng và bỏ version.

Chưa có bằng chứng runtime Order hoặc Payment thật. R17 giữ unique theo tenant, loại và reservation như Plan 06. Trạng thái PAID do issue mismatch vẫn phụ thuộc Order cung cấp chứng từ đúng. Chưa bật Plan 07.

### Đợt 17 · Verification Plan 01–06

Base 038dc6d. Code 9da38ea và e6a718f. [Contract và runbook năm ca](../sales-payment/TUAN_INVENTORY.md#runbook-chạy-chung-đợt-17). Kết quả dưới đây dùng PostgreSQL 17 cô lập, HTTP loopback và test double. Chưa chạy E2E Order/Payment.

| Mục | Bằng chứng | Phần cần kiểm tra chung |
|---|---|---|
| D16-01 | ReconcileReservations dùng `close-unpaid:{reservationId}` cho scheduler và manual. ReservationPostgresIntegrationTest kiểm tra mất phản hồi, UNKNOWN, PAID, restart, lease, fence và checkpoint. HttpOrderPaymentReconciliationClientTest kiểm tra header, timeout và lỗi | Receiver hỏi lại Payment trên UNKNOWN, replay terminal và khóa cạnh tranh nguyên tử |
| D16-02 | JdbcOutboxStore lấy created_at làm occurredAt. ReservationExpiredOutboxPublisherTest kiểm tra POST /internal/orders/events, envelope v1, 503, timeout sau nhận, body lỗi, 204 và cùng eventId. DispatchOutboxEventsTest kiểm tra retry, defer và publish | Xác nhận ACK, credential và lưu inbox bền vững |
| D16-03 | PG kiểm tra đúng một event sau khi đóng, không có event khi issue thắng. OrderDouble kiểm tra đơn chờ đủ điều kiện, đã trả, đang thu, reservation thay thế và giao trùng | Kiểm tra CANCELLED và lý do RESERVATION_EXPIRED ở Order thật |
| D16-04 | InternalReservationAuthWebTest, ReservationControllersTest và OrderReservationPostgresIntegrationTest kiểm tra hai cơ chế, header thiếu/sai/mâu thuẫn, quyền, tenant, guarantee và delayed release giữ S/R | Shared token chưa chứng minh riêng caller. Chỉ chạy trong mạng tin cậy |
| D16-05 | PG kiểm tra tie-break, tenant, replay issue và ledger. MockMvc kiểm tra JSON COMMITTED. P15 từ chối giá sai hoặc version cũ cùng giá, trả currentSellingPrice, xác nhận lại thành công. HALF_UP nguyên VND giữ nguyên | Order cập nhật DTO, kiểm tra ACTIVE + VERIFIED còn hạn và guarantee trước thu |
| D16-06 | Regression bên dưới. main 9a55133 và Phase 2 f7bd164 là tổ tiên của HEAD | GitHub API trả 404, chưa xác minh PR, Draft và CI. Chưa Ready hoặc triển khai Plan 07 |

- JDK 22, Maven wrapper `./mvnw.cmd -o package` từng service với PRODUCT_TEST_JDBC_URL và INVENTORY_TEST_JDBC_URL. Product 61, Inventory 137, không skip, tổng 198. Trong đó 68 PG gồm Product 5 + 6, Inventory core 7, OrderReservation 14, Reservation 13, ReturnReceipt 8, StockCount 15.
- Migration 005 trên clone sạch của template 004 (A), test_inventory_005_upgrade.ps1 (B–H), verify_inventory_005.psql đạt. Dùng lại cluster test đợt 16, không thay schema môi trường chung.
- Web `node --test tests/*.test.mts` 35, `vitest run` 59, `tsc --noEmit`, `eslint .`, `npm run build` đạt. Smoke trình duyệt đợt 16 chưa chạy lại đợt này.
- Giữ hai cờ client tắt mặc định. Với guarantee chưa có kết quả cuối, R có thể còn giữ lâu. R17 hiện chống trùng theo tenant, loại cảnh báo và reservation. Chưa phân biệt nhiều paymentId khác nhau trên cùng reservation.
