# Phase 4 · Return Receiving & System Hardening (BE + FE) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.
> **Trạng thái:** Kế hoạch đã rà soát sau vòng review độc lập — chưa triển khai code, chưa sửa schema/migration, chưa sửa `order-service`, chưa commit.

**Goal:** Triển khai đầy đủ nghiệp vụ tiếp nhận hàng trả vào kho (`FR-INV10`, `T01–T15`), hỗ trợ nhận nhiều đợt khi Sales ở trạng thái xử lý (`F10`), truy vết lịch sử phiếu nhận trả hỏng 100% (`F11`), hoàn thiện liên kết 2 chiều sự cố `T14` ↔ kiểm kê (`F12`), đồng bộ kết quả sang Sales qua Outbox (`F03`), hoàn tất `FR-INV07` và thực hiện kiểm thử hồi quy toàn hệ thống.

**Architecture:** `inventory-service` mở rộng schema bằng migration `006_return_receiving_incidents.sql` (lý do hỏng theo dòng, bảng `return_discrepancy_incidents`, trigger bất biến phiếu đã xác nhận, gắn FK liên kết `source_incident_id` / `linked_count_id`). Giao tiếp với Sales đi qua `SalesReturnClient` (xác thực service `F04`) và hai `OutboxEventPublisher` (`RETURN_RECEIPT_CONFIRMED`, `RETURN_DISCREPANCY_REPORTED`) chạy trên `OutboxRelayScheduler` của Plan 02 (`F03`) để chống mất đồng bộ mà không cần broker ngoài. Thay thế `FailClosedReturnIncidentLinkPort` (Plan 04) bằng `JdbcReturnIncidentLinkPort` (`@Primary`) cho luồng `F12`. Giao diện kho bổ sung tab "Nhận hàng trả" và tab con thứ 3 trong Lịch sử kho cho phiếu nhận trả (gồm phiếu hỏng 100% — `F11`).

**Tech Stack:** Java 21, Spring Boot 4.1.1 (`webmvc`, `jdbc`, `validation`), PostgreSQL 16 (`inventory_db`), Next.js 16.3.5 / React 19 / TypeScript 5 (`web/`).

**Spec:** [`docs/requirements/product-inventory-spec.md`](../requirements/product-inventory-spec.md) (§6 INV10 & T01–T15, §7 Sales↔Inventory, §8, §9, §10) · Phụ thuộc: Plan 06 + Chốt hợp đồng Sales Return (`XN-ORDER-06`).

## Global Constraints

- **Quyền nhận trả (`T01–T02`):** Bắt buộc `inventory.return.receive` (`OWNER`, `WAREHOUSE_STAFF`); thu ngân chỉ có `sales.*` bị từ chối `403`.
- **Hàng chờ duyệt/chờ phân loại (`T03`, `T12`):** Để riêng và ghi nhãn thủ công tại cửa hàng; không nhập vào phiếu kho, không tính vào hạn mức đã dùng, không cộng `S`, không tính vào số thực đếm kiểm kê.
- **Điều kiện còn được tiếp nhận & độc lập hoàn tiền (`T04`, `F10`):** Đối chiếu `infra/postgres/sql/05_sales.sql` (`return_requests.status` gồm `REQUESTED/APPROVED/REJECTED/PROCESSING/COMPLETED`, `stock_return_status` gồm `NOT_REQUIRED/PENDING/PARTIAL/RECEIVED`, `refund_status` gồm `NONE/PENDING/SUCCEEDED/FAILED`). Không khóa cứng `status == APPROVED` vì Sales có thể chuyển `PROCESSING` sau đợt nhận đầu hoặc khi đang hoàn tiền. Tiếp nhận hợp lệ khi Sales xác nhận `canReceiveStock == true` (`XN-ORDER-06`), `stockReturnStatus IN ('PENDING','PARTIAL')`, `approvedQuantity > 0`, có `SALE_OUT` gốc và còn hạn mức kép `T13` — bất kể `refundStatus` (`NONE`/`PENDING`/`SUCCEEDED`/`FAILED`). Không tự quyết định vòng đời Sales thay nhóm Order.
- **Cấu trúc phiếu nhận (`T05–T08`):** 1 phiếu thuộc 1 `return_id` và 1 `order_id`, tối đa 1 dòng mỗi `return_item_id`, nhận được hàng `DISCONTINUED` (không tự mở bán lại), không lưu nháp server (`status = CONFIRMED`), kiểm tra toàn phiếu nguyên tử (chặn nếu bất kỳ dòng nào lỗi hoặc đang kiểm kê).
- **Bán được vs Hỏng (`T09–T10`, `F11`):** Nhập `receivedQuantity > 0` và `0 <= damagedQuantity <= receivedQuantity`; BE tính `sellableQuantity = receivedQuantity − damagedQuantity`. Có hàng hỏng (`damagedQuantity > 0`) bắt buộc chọn lý do hỏng theo dòng (`PHYSICAL_DAMAGE`, `PACKAGING_BROKEN`, `EXPIRED`, `QUALITY_COMPROMISED`, `OTHER` kèm mô tả không trắng). Chỉ dòng `sellableQuantity > 0` tạo đúng 1 `RETURN_IN` tăng `S` (giữ `R`); dòng hỏng 100% vẫn lưu trên `return_receipt_items` và tra cứu được trong lịch sử phiếu nhận trả (`F11`), **không** tạo `RETURN_IN` số lượng `0` và **không** tạo `STOCK_OUT`.
- **Hạn mức kép (`T13`):** Khóa `SALE_OUT` gốc (`stock_transactions FOR UPDATE`):
  $$\text{maxRemaining} = \min\Big(\text{saleOutQty} - \sum \text{received}_{\text{order\_item\_id}},\; \text{approvedQty} - \sum \text{received}_{\text{return\_item\_id}}\Big)$$
  (tính trên mọi phiếu `CONFIRMED`, gồm cả hàng hỏng). Vượt thì từ chối trả rõ `remainingAllowed`, không tự cắt.
- **Cảnh báo gộp 1 lần/phiếu (`T11`):** Phiếu xác nhận có `>= 1` dòng hỏng → phát **đúng 1** `inventory_alerts(RETURN_DAMAGED, receipt_id)`; retry không trùng; phiếu khác có hỏng cảnh báo riêng.
- **Sự cố sau xác nhận (`T14`, `F12`):** Ghi nhận sự cố báo cả Chủ hộ (`inventory_alerts(RETURN_DISCREPANCY)`) và Sales (`outbox_events(RETURN_DISCREPANCY_REPORTED)`), kể cả khi chỉ sai phân loại hỏng/tốt; giữ nguyên phiếu gốc; không bù trực tiếp `RETURN_IN` qua `K10`; liên kết 2 chiều với kiểm kê `INV04–05` (chỉ sửa `S`, không sửa hạn mức trả, số thực nhận hay tiền hoàn).
- **Tách rõ kiểm chứng nội bộ vs liên service:** Không tuyên bố hoàn tất end-to-end `FR-INV10` chỉ dựa trên mock `SalesReturnClient`; cần kiểm thử tích hợp thật với `order-service` sau khi chốt `XN-ORDER-06`.

## Review Focus

1. **Nhận nhiều đợt khi Sales chuyển `PROCESSING` & hoàn tiền đang xử lý (`F10`, `T04`, `T13`):** Đợt 1 nhận 2/5 (1 hỏng) khi `status=APPROVED, refundStatus=NONE` → `S +1`; Sales chuyển `status=PROCESSING, stockReturnStatus=PARTIAL, refundStatus=PENDING` (hoặc `SUCCEEDED`/`FAILED`) → đợt 2 nhận tiếp 2/5 vẫn hợp lệ (không bị chặn vì `status != APPROVED`); 2 request đồng thời mỗi request nhận 2 trên phần còn 3 → khóa `SALE_OUT`, chỉ 1 thắng (tổng nhận 4), request kia trả `409 RETURN_ALLOWANCE_EXCEEDED` với `remainingAllowed = 1` (test ở Task 2 & Task 3).
2. **Truy vết đầy đủ phiếu nhận trả hỏng 100% không tạo `RETURN_IN` 0 (`F11`, `T09–T11`):** Xác nhận phiếu gồm duy nhất dòng hỏng 100% (`received=2, damaged=2, sellable=0`) → 0 bản ghi `RETURN_IN` và 0 `STOCK_OUT` trong `stock_transactions`, 1 `inventory_alerts(RETURN_DAMAGED)`, VÀ tra cứu được phiếu đó trong `GET /api/inventory/return-receipts` lẫn `GET /api/inventory/return-receipts/{receiptId}` (và theo `receiptCode` / `orderId`) trên tab Lịch sử kho (test ở Task 2, Task 3 & Task 4).
3. **Vòng đời liên kết 2 chiều sự cố `T14` ↔ kiểm kê (`F12`, `T14`):** Tạo sự cố `T14` cho phiếu nhận sai 5 thay vì 3 → mở phiên kiểm kê mang `sourceIncidentId` → (a) nếu phiên `CANCELLED`/`EXPIRED`, `linked_count_id` vẫn `NULL` cho phép mở phiên khác; (b) nếu phiên `COMPLETED` (`Δ = 0` hoặc `Δ = −2`), gắn `linked_count_id = count_id` trên sự cố; (c) khi Chủ hộ duyệt `Δ = −2`, chỉ `S` giảm 2, `return_receipt_items` và hạn mức trả giữ nguyên; nhân viên khác xem sự cố không thấy chi tiết phiên của người đếm (test ở Task 3 & Task 4).
4. **Outbox đồng bộ kết quả phiếu nhận trả & sự cố `T14` sang Sales (`F03`):** Nếu `SalesReturnClient` timeout sau khi Inventory đã commit `return_receipts(CONFIRMED)` hoặc `return_discrepancy_incidents`, `OutboxRelayScheduler` tự retry gửi lại cùng `eventId`/`receiptId`/`incidentId` và Sales deduplicate nên mỗi dòng phiếu chỉ được tính đúng 1 lần (test ở Task 2 & Task 3).
5. **Khóa sửa form khi timeout (`F08`, `T07–T08`) & tiến độ không cộng lẫn đơn vị (`T15`):** Gửi phiếu nhận trả gặp timeout → `UNCERTAIN_LOCKED`, tra `GET /api/inventory/operations/CONFIRM_RETURN_RECEIPT/{key}` trước khi mở sửa; yêu cầu trả có 1 dòng `chai` nhận đủ và 1 dòng `kg` còn thiếu → hiển thị `1/2 dòng hoàn tất`, trạng thái `PARTIAL` (test ở Task 4).

## Điểm chưa chốt cần phối hợp liên nhóm (KHÔNG tự quyết định thay)

- `[CẦN CHỐT - XN-ORDER-06]` Nhóm Order/Sales xác nhận hợp đồng HTTP `SalesReturnClient` (bảo vệ bằng xác thực service `F04`):
  - `GET /internal/sales/returns?tenantId=...&receivableOnly=true&q=...` — trả danh sách yêu cầu còn tiếp nhận được kèm `status`, `stockReturnStatus`, `refundStatus`, `canReceiveStock` (Sales tự suy từ vòng đời của mình, không buộc Inventory đoán).
  - `GET /internal/sales/returns/{returnId}?tenantId=...` — chi tiết yêu cầu trả & `approvedQuantity` từng `returnItemId`, `orderItemId`, `productId`, `unitCode`, `quantityScale`, `canReceiveStock`, `stockReturnStatus`, `refundStatus`.
  - `POST /internal/sales/returns/{returnId}/receipts` — Inventory gửi kết quả từng phiếu `CONFIRMED` kèm `eventId` và `receiptId` (Sales xử lý idempotent, chỉ cộng mỗi `receiptItemId` một lần và cập nhật `return_items.received_quantity` + `return_requests.stock_return_status`).
  - `POST /internal/sales/returns/{returnId}/discrepancies` — Inventory báo sự cố `T14` kèm `eventId` và `incidentId` để Sales đối chiếu hạn mức/tiền hoàn mà không sửa phiếu gốc.
- `[CẦN CHỐT - XN-DB-05]` Review migration `infra/postgres/migrations/inventory_db/006_return_receiving_incidents.sql`.
- `[CẦN CHỐT - NFR]` Nhóm thống nhất phạm vi tải, môi trường và bộ đo chỉ tiêu phi chức năng (500 CCU, độ trễ, coverage) nêu cuối §9 của spec trước khi nghiệm thu cuối khóa.

---

## File Structure

- **Migration & Checks:**
  - Create: `infra/postgres/migrations/inventory_db/006_return_receiving_incidents.sql`
  - Create: `infra/postgres/checks/verify_inventory_006.psql`
- **Backend (`services/inventory-service/src/main/java/com/ragpos/inventory_service/`):**
  - Create: `domain/model/DamageReasonCode.java` (`PHYSICAL_DAMAGE`, `PACKAGING_BROKEN`, `EXPIRED`, `QUALITY_COMPROMISED`, `OTHER`)
  - Create: `domain/model/ReturnDiscrepancyType.java` (`WRONG_QUANTITY`, `WRONG_CLASSIFICATION`, `OTHER`)
  - Create: `application/port/out/SalesReturnClient.java`, `ReturnReceiptStore.java`
  - Create: `application/command/ConfirmReturnReceipt.java` (`FR-INV10`, `T04–T13`, `F10`)
  - Create: `application/command/ReportReturnDiscrepancy.java` (`T14`, `F12`)
  - Create: `application/query/QueryReturnReceiving.java` (`T01–T02`, `T15`, tra cứu phiếu toàn hỏng `F11`, hoàn tất `FR-INV07`)
  - Create: `adapter/out/client/HttpSalesReturnClient.java`, `ReturnReceiptOutboxPublisher.java`, `ReturnDiscrepancyOutboxPublisher.java` (`F03`)
  - Create: `adapter/out/persistence/JdbcReturnReceiptStore.java`, `JdbcReturnIncidentLinkPort.java` (`@Primary` thay `NoOpReturnIncidentLinkPort` của Plan 04 — `F12`)
  - Create: `adapter/in/web/ReturnReceiptController.java`
  - Modify: `adapter/out/persistence/JdbcLedgerQueryStore.java` (mở rộng chi tiết `RETURN_IN` kèm `receiptCode`, hàng hỏng & sự cố `T14`)
- **Frontend (`web/features/inventory/`):**
  - Create: `web/features/inventory/return-api.ts`
  - Create: `web/features/inventory/return-helpers.ts` (pure TS không dùng `@/`: tính `sellableQuantity = received - damaged`, kiểm tra hạn mức, tiến độ theo số dòng hoàn tất `T15`, validate lý do hỏng)
  - Create: `web/features/inventory/return-receive-drawer.tsx` (form nhận trả nhiều dòng, nhắc để riêng/ghi nhãn hàng chờ `T03`/`T12`, tự tính bán được, `SubmissionState` `F08`, cảnh báo rời form `T07–T08`)
  - Create: `web/features/inventory/return-incident-modal.tsx` (báo sai sót `T14` + nút mở kiểm kê truyền `sourceIncidentId` `F12`)
  - Create: `web/features/inventory/return-receipt-detail-drawer.tsx` (mở chi tiết phiếu theo `receiptId`/`receiptCode`, gồm cả phiếu hỏng 100% và liên kết kiểm kê đúng quyền `F11`/`F12`)
  - Create: `web/features/inventory/returns-tab.tsx` (danh sách & tiến độ trả hàng `T01–T02`, `T15`)
  - Modify: `web/features/inventory/ledger-tab.tsx` (thêm tab con thứ 3 **"Phiếu nhận trả (gồm hàng hỏng)"** phân biệt rõ với giao dịch đổi `S` — `F11`), `owner-alerts-bar.tsx`, `screen.tsx`
- **Tests:**
  - Create: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/ConfirmReturnReceiptTest.java`
  - Create: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/ReportReturnDiscrepancyTest.java`
  - Create: `services/inventory-service/src/test/java/com/ragpos/inventory_service/adapter/in/web/ReturnReceiptControllerTest.java`
  - Create: `services/inventory-service/src/test/java/com/ragpos/inventory_service/ReturnReceivingPostgresIntegrationTest.java`
  - Create: `web/tests/return-helpers.test.mts`
  - Create (khi chốt `XN-FE-TEST`): `web/tests/components/return-receiving.test.tsx`

---

### Task 1: Migration `006_return_receiving_incidents.sql`, `SalesReturnClient` & Outbox Publishers (`F03`, `F10`, `F12`)

**Files:**
- Create: `infra/postgres/migrations/inventory_db/006_return_receiving_incidents.sql`
- Create: `infra/postgres/checks/verify_inventory_006.psql`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/domain/model/DamageReasonCode.java`, `ReturnDiscrepancyType.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/port/out/SalesReturnClient.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/client/HttpSalesReturnClient.java`, `ReturnReceiptOutboxPublisher.java`, `ReturnDiscrepancyOutboxPublisher.java`

**Interfaces:**
- Produces:
  - `SalesReturnClient.listReceivableReturns(UUID tenantId, String query)` -> `List<SalesReturnSummary>` (trả `status`, `stockReturnStatus`, `refundStatus`, `canReceiveStock`, `completedLineCount`, `totalLineCount`).
  - `SalesReturnClient.findReturnDetail(UUID tenantId, UUID returnId)` -> `Optional<SalesReturnDetail>`.
  - `ReturnReceiptOutboxPublisher` (`eventType = "RETURN_RECEIPT_CONFIRMED"`) và `ReturnDiscrepancyOutboxPublisher` (`eventType = "RETURN_DISCREPANCY_REPORTED"`) triển khai `OutboxEventPublisher` từ Plan 02 Task 8.

- [ ] **Step 1: Viết `006_return_receiving_incidents.sql` và `verify_inventory_006.psql`**
  - **Thứ tự DDL tương thích dữ liệu lịch sử (`V2-09` — bảo toàn `condition_note` và không suy diễn nguyên nhân hỏng cũ):**
    1. Mở rộng `return_receipts` (nullable an toàn với dữ liệu cũ): `receipt_code VARCHAR(40)` (`UNIQUE(tenant_id, receipt_code)`), `operation_id UUID` (`FK(tenant_id, operation_id) -> operation_requests`).
    2. Mở rộng `return_receipt_items`: thêm 2 cột nullable `damage_reason_code VARCHAR(40)` và `damage_reason_detail TEXT`, **giữ nguyên hoàn toàn** cột `condition_note` và mọi bản ghi lịch sử có `damaged_quantity > 0` mà không bịa nguyên nhân hư hỏng.
    3. Áp dụng ràng buộc kiểm tra cho **mọi dữ liệu mới** bằng PostgreSQL `NOT VALID`:
       `ALTER TABLE return_receipt_items ADD CONSTRAINT return_receipt_items_damage_reason_chk CHECK (damaged_quantity = 0 OR (damage_reason_code IS NOT NULL AND (damage_reason_code <> 'OTHER' OR btrim(COALESCE(damage_reason_detail, '')) <> ''))) NOT VALID;`
       - PostgreSQL bắt buộc thực thi `NOT VALID` CHECK trên **mọi `INSERT`/`UPDATE` mới**, đồng thời không làm gãy migration trên dòng lịch sử có `damaged_quantity > 0, damage_reason_code IS NULL` (trường hợp cần `VALID` toàn bảng bằng mã kỹ thuật `'LEGACY_UNSPECIFIED'` được ghi rõ là lựa chọn cần xác nhận tại `[CẦN CHỐT - XN-DB-05]`, không tự quyết định).
    4. Tạo `return_discrepancy_incidents(incident_id UUID PK DEFAULT gen_random_uuid(), tenant_id UUID NOT NULL, receipt_id UUID NOT NULL, receipt_item_id UUID, return_id UUID NOT NULL, order_id UUID NOT NULL, product_id UUID NOT NULL, discrepancy_type VARCHAR(30) NOT NULL CHECK IN ('WRONG_QUANTITY','WRONG_CLASSIFICATION','OTHER'), description TEXT NOT NULL, linked_count_id UUID, reported_by UUID NOT NULL, reported_at TIMESTAMPTZ NOT NULL DEFAULT now(), UNIQUE(tenant_id, incident_id), FOREIGN KEY (tenant_id, receipt_id) REFERENCES return_receipts(tenant_id, receipt_id), FOREIGN KEY (tenant_id, product_id, linked_count_id) REFERENCES stock_counts(tenant_id, product_id, count_id))`.
    5. Bổ sung FK từ `stock_count_sessions(tenant_id, source_incident_id)` và `stock_counts(tenant_id, source_incident_id)` sang `return_discrepancy_incidents(tenant_id, incident_id)` (an toàn vì cột mới đều `NULL`).
    6. Trigger `BEFORE UPDATE OR DELETE ON return_receipts` (khi `OLD.status = 'CONFIRMED'`) và `return_receipt_items` từ chối sửa/xóa (`G4`, `T14`).
  - `verify_inventory_006.psql` (`V2-04`, `V2-09`, `V3-07`): chạy **ngay sau khi áp dụng `006_return_receiving_incidents.sql` trên schema `005` (16 bảng)**, kiểm tra chính xác **17 bảng `public`** theo tên (16 bảng sau migration `005` + `return_discrepancy_incidents`), constraint `return_receipt_items_damage_reason_chk` (`NOT VALID`), FK 2 chiều `source_incident_id`/`linked_count_id`, trigger bất biến và bản ghi `006_return_receiving_incidents` trong `ragpos_meta.schema_migrations`.

- [ ] **Step 2: Implement enums, `SalesReturnClient`, `HttpSalesReturnClient`, `ReturnReceiptOutboxPublisher`, `ReturnDiscrepancyOutboxPublisher`**

- [ ] **Step 3: Commit** (`feat(inventory): add migration 006, SalesReturnClient, and return outbox publishers`)

---

### Task 2: Xác nhận Phiếu Nhận Hàng Trả Nhiều Dòng, Hạn mức Kép `T13` & Cảnh báo Gộp `T11` (`F10`)

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/port/out/ReturnReceiptStore.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/ConfirmReturnReceipt.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcReturnReceiptStore.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/ConfirmReturnReceiptTest.java`

**Interfaces:**
- Consumes: `SalesReturnClient`, `ProductCatalogClient`, `ActiveCountLockChecker`, `OperationRequestSupport`, `AlertStore`, `OutboxStore`.
- Produces:
  - `ConfirmReturnReceipt.execute(ConfirmCommand cmd)` -> `ReturnReceiptView(UUID receiptId, String receiptCode, UUID returnId, UUID orderId, Instant receivedAt, List<ReturnReceiptLineView> lines, boolean damagedAlertCreated)`.

- [ ] **Step 1: Viết failing tests trong `ConfirmReturnReceiptTest`**

**Test Scenarios (TDD — RED → GREEN, mỗi scenario cài thành `@Test` riêng với assertion cụ thể):**
1. `acceptsMultiBatchReceiptsWhenSalesIsProcessingAndRefundIsPendingOrSucceeded`:
   - *Precondition:* Sales trả `status="PROCESSING", stockReturnStatus="PARTIAL", canReceiveStock=true, refundStatus="PENDING"` (và lặp test với `"SUCCEEDED"` / `"FAILED"`); `approved=5, sold=5`, đã nhận `2` (`1` hỏng).
   - *Action & Assertions:* (a) Nhận `4` → `assertThrows(409, "RETURN_ALLOWANCE_EXCEEDED")` với `remainingAllowed=3` (không tự cắt); (b) nhận `3` gồm `1` hỏng (`PHYSICAL_DAMAGE`, `key="ret-2"`) → `S += 2` (1 `RETURN_IN`), `R` không đổi, 1 `inventory_alerts(RETURN_DAMAGED)`, 1 `outbox_events(RETURN_RECEIPT_CONFIRMED)`; (c) replay `key="ret-2"` → trả cùng `receiptId`, `S` không đổi, vẫn 1 alert & 1 outbox.
2. `records100PercentDamagedReceiptWithoutZeroReturnInAndConsolidatesDamageAlert`:
   - *Precondition:* Dòng X (`received=3, damaged=1, reason=OTHER`), dòng Y (`received=2, damaged=2, reason=EXPIRED`).
   - *Action & Assertions:* (a) `detail` của X trắng → `assertThrows(400)`, `0` phiếu, `0` alert; (b) `detail="móp"` → X tạo `1 RETURN_IN (+2)`, Y tạo `0 RETURN_IN` và `0 STOCK_OUT`, `return_receipt_items` lưu đủ X và Y, Chủ hộ nhận **đúng 1** `inventory_alerts(RETURN_DAMAGED, receiptId)` gộp cả X và Y.
3. `blocksNotEligibleDuplicateReturnItemOrActiveCountSession`:
   - *Action & Assertions:* (a) `stockReturnStatus="NOT_REQUIRED"` hoặc `canReceiveStock=false` → `assertThrows(409, "RETURN_NOT_ELIGIBLE")`; (b) 2 dòng trùng `returnItemId` hoặc dòng thuộc `returnId` khác → `assertThrows(400)`; (c) dòng Y đang kiểm kê → `assertThrows(409)` với `lineErrors=[Y]`, không ghi cả X lẫn Y.
   - *RED:* Fail do chưa có `ConfirmReturnReceipt`.

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=ConfirmReturnReceiptTest`
Expected: FAIL.

- [ ] **Step 3: Implement `ConfirmReturnReceipt` và `JdbcReturnReceiptStore.confirmReceipt(...)`**
  - Trong 1 local transaction: claim `operation_requests` → khóa `SALE_OUT` gốc (`stock_transactions FOR UPDATE`) và `inventory_balances FOR UPDATE` theo `product_id ASC` → kiểm tra `ActiveCountLockChecker` → kiểm tra hạn mức kép `T13` → chèn `return_receipts(CONFIRMED)`, `return_receipt_items`, `stock_transactions(RETURN_IN)` **chỉ** cho dòng `sellableQuantity > 0`, cập nhật `inventory_balances`, chèn `inventory_alerts(RETURN_DAMAGED)` (nếu có dòng hỏng) và `outbox_events(RETURN_RECEIPT_CONFIRMED)` → hoàn tất `operation_requests(SUCCEEDED)`. `OutboxRelayScheduler` chuyển sự kiện sang Sales bền vững kể cả khi Sales tạm lỗi.

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `bash ./mvnw -B test -Dtest=ConfirmReturnReceiptTest`
Expected: PASS.

- [ ] **Step 5: Commit** (`feat(inventory): implement multi-line return receipt confirmation, F10 eligibility, and T11 alert`)

---

### Task 3: Báo Sự cố `T14`, Liên kết 2 chiều Kiểm kê (`F12`), Truy vết Phiếu Toàn hỏng (`F11`) & Postgres Tests

**Files:**
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/command/ReportReturnDiscrepancy.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/application/query/QueryReturnReceiving.java`
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcReturnIncidentLinkPort.java` (`@Primary` thay `NoOpReturnIncidentLinkPort`)
- Create: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/in/web/ReturnReceiptController.java`
- Modify: `services/inventory-service/src/main/java/com/ragpos/inventory_service/adapter/out/persistence/JdbcLedgerQueryStore.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/application/command/ReportReturnDiscrepancyTest.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/adapter/in/web/ReturnReceiptControllerTest.java`
- Test: `services/inventory-service/src/test/java/com/ragpos/inventory_service/ReturnReceivingPostgresIntegrationTest.java`

**Interfaces:**
- Produces (Public REST):
  - `GET /api/inventory/returns` (`inventory.return.receive`) — danh sách yêu cầu trả kèm tiến độ theo số dòng hoàn tất (`T01–T02`, `T15`).
  - `GET /api/inventory/returns/{returnId}` (`inventory.return.receive`) — chi tiết từng dòng (`approvedQuantity`, `receivedQuantity`, `sellableQuantity`, `damagedQuantity`, `remainingAllowed`, phiếu liên quan & sự cố `T14`).
  - `POST /api/inventory/returns/{returnId}/receipts` (`inventory.return.receive`, `Idempotency-Key`, `operation_type = CONFIRM_RETURN_RECEIPT`) — xác nhận phiếu nhận trả (`FR-INV10`).
  - `GET /api/inventory/return-receipts` (`inventory.history.read` hoặc `inventory.return.receive`) — lọc `from`, `to`, `productId`, `orderId`, `returnId`, `receiptCode`, `damagedOnly`; **bao gồm cả phiếu hỏng 100% không có `RETURN_IN`** (`F11`).
  - `GET /api/inventory/return-receipts/{receiptIdOrCode}` (`inventory.history.read` hoặc `inventory.return.receive`) — mở chi tiết phiếu nhận trả bằng `receiptId` hoặc `receiptCode`, trả kèm `returnInTransactionId` (nullable khi hỏng 100%), lý do hỏng, và `incidents[]` (chỉ trả chi tiết phiên kiểm kê liên kết khi user là `OWNER` hoặc chính người đếm theo `SC16–17`/`SC25` — `F12`).
  - `POST /api/inventory/return-receipts/{receiptId}/incidents` (`inventory.return.receive` hoặc `OWNER`, `Idempotency-Key`, `operation_type = REPORT_RETURN_DISCREPANCY`) — tạo sự cố `T14` (`WRONG_QUANTITY` hoặc `WRONG_CLASSIFICATION`), ghi `inventory_alerts(RETURN_DISCREPANCY)` cho Chủ hộ + `outbox_events(RETURN_DISCREPANCY_REPORTED)` báo Sales.

- [ ] **Step 1: Viết failing tests trong `ReportReturnDiscrepancyTest`, `ReturnReceiptControllerTest` và `ReturnReceivingPostgresIntegrationTest`**

**Test Scenarios (TDD — RED → GREEN):**
1. `ReportReturnDiscrepancyTest.reportsQuantityAndClassificationIncidentsAndLinksCountBidirectionally`:
   - *Action & Assertions:* (a) Báo `WRONG_QUANTITY` (thực nhận 3, đã xác nhận 5) → tạo incident, `1 RETURN_DISCREPANCY` alert, `1 outbox(RETURN_DISCREPANCY_REPORTED)` sang Sales, phiếu gốc không đổi; (b) báo `WRONG_CLASSIFICATION` (1 hỏng ghi nhầm thành tốt) → tạo incident + alert + outbox độc lập với `T11`; (c) mở phiên kiểm kê mang `sourceIncidentId` rồi hủy (`CANCELLED`) → `incident.linkedCountId == null`; (d) mở phiên thứ 2 mang `sourceIncidentId` và gửi `delta=-2` → `incident.linkedCountId == countId`; (e) Chủ hộ duyệt `delta=-2` → `S` giảm `2`, `return_receipt_items` và hạn mức trả giữ nguyên.
2. `ReturnReceiptControllerTest`: thu ngân thiếu `inventory.return.receive` gọi API trả hàng hoặc tra `GET /api/inventory/operations/CONFIRM_RETURN_RECEIPT/{key}` → `403`; nhân viên A tra khóa `CONFIRM_RETURN_RECEIPT`/`REPORT_RETURN_DISCREPANCY` có `actor_user_id` của nhân viên B → `403`/`404` (`V3-03`); nhân viên xem chi tiết phiếu trả có `incident` gắn phiên kiểm kê của đồng nghiệp → thấy thông tin sự cố nhưng ẩn chi tiết phiên của đồng nghiệp (`SC17`, `F12`).
3. `ReturnReceivingPostgresIntegrationTest` (`INVENTORY_TEST_JDBC_URL`):
   - **Test 4 bước DB & dữ liệu lịch sử (`F20`, `V2-04`, `V2-09`):** (a) chạy `005` trên DB sạch kiểm tra đủ **17 bảng `public`**; (b) chạy `005` trên DB đã có sẵn 4 loại phiếu lịch sử: phiếu không hỏng (`damaged=0`), phiếu hỏng một phần (`damaged=1, condition_note="móp nhẹ"`), phiếu hỏng toàn bộ (`sellable=0, damaged=2, condition_note="vỡ"`), và phiếu hỏng lịch sử **thiếu `condition_note` (`NULL`)** → migration `005` thành công không lỗi, bảo toàn nguyên `condition_note` và giữ `damage_reason_code IS NULL` không bịa nguyên nhân; (c) chạy lại `005` lần 2 không lỗi; (d) sau migration, thử `INSERT` dòng mới có `damaged_quantity = 1, damage_reason_code = NULL` → bị PostgreSQL từ chối với SQLSTATE `23514` (`return_receipt_items_damage_reason_chk`)!
   - **Test F11:** phiếu hỏng 100% không sinh dòng nào trong `stock_transactions`, nhưng `GET /api/inventory/return-receipts?orderId=...` và `GET /api/inventory/return-receipts/{receiptCode}` trả đầy đủ chi tiết phiếu và lý do hỏng.
   - **Test concurrency:** 2 thread đồng thời nhận 2 phiếu mỗi phiếu 2 trên hạn mức còn 3 → khóa `SALE_OUT`, chỉ 1 thắng; trigger chặn sửa/xóa `return_receipts(CONFIRMED)` và `return_receipt_items`.

- [ ] **Step 2: Chạy tests xác nhận FAIL**

Run: `bash ./mvnw -B test -Dtest=ReportReturnDiscrepancyTest,ReturnReceiptControllerTest`
Expected: FAIL.

- [ ] **Step 3: Implement `ReportReturnDiscrepancy`, `QueryReturnReceiving`, `JdbcReturnIncidentLinkPort`, `ReturnReceiptController` và mở rộng `JdbcLedgerQueryStore`**

- [ ] **Step 4: Chạy verify BE**

Run: `bash ./mvnw -B verify` (từ `services/inventory-service`)
Expected: `BUILD SUCCESS`.
Khi có PostgreSQL local: chạy thêm với `INVENTORY_TEST_JDBC_URL` và `verify_inventory_006.psql`.

- [ ] **Step 5: Commit** (`feat(inventory): implement T14 incident linkage, 100%-damaged receipt history, and Postgres tests`)

---

### Task 4: Frontend Nhận Hàng Trả (`T01–T15`), Truy vết Phiếu Hỏng (`F11`) & Liên kết Kiểm kê (`F12`)

**Files:**
- Create: `web/features/inventory/return-api.ts`
- Create: `web/features/inventory/return-helpers.ts`
- Create: `web/features/inventory/return-receive-drawer.tsx`
- Create: `web/features/inventory/return-incident-modal.tsx`
- Create: `web/features/inventory/return-receipt-detail-drawer.tsx`
- Create: `web/features/inventory/returns-tab.tsx`
- Modify: `web/features/inventory/ledger-tab.tsx`, `owner-alerts-bar.tsx`, `screen.tsx`
- Test: `web/tests/return-helpers.test.mts`
- Create (khi chốt `XN-FE-TEST`): `web/tests/components/return-receiving.test.tsx`

**Interfaces:**
- Produces:
  - `computeSellableQuantity(received: number, damaged: number)` -> `number`
  - `summarizeReturnLineProgress(lines: { approvedQuantity: number; receivedQuantity: number }[])` -> `{ completedLines: number, totalLines: number, computedStatus: "PENDING" | "PARTIAL" | "RECEIVED" }` (không cộng lẫn đơn vị `T15`).
  - `validateReturnReceiptForm(lines)` -> `Record<string, string>`.

- [ ] **Step 1: Viết failing unit test `web/tests/return-helpers.test.mts`**

```ts
import test from "node:test";
import assert from "node:assert/strict";
import {
  computeSellableQuantity,
  summarizeReturnLineProgress,
  validateReturnReceiptForm,
} from "../features/inventory/return-helpers.ts";

test("computes sellable quantity, enforces damage reason, and counts completed lines without mixing units", () => {
  assert.equal(computeSellableQuantity(3, 1), 2);
  assert.equal(computeSellableQuantity(2, 2), 0);

  const errs = validateReturnReceiptForm([
    { returnItemId: "ri-1", receivedQuantity: "2", damagedQuantity: "2", damageReasonCode: "OTHER", damageReasonDetail: "  ", remainingAllowed: 2, quantityScale: 0 },
  ]);
  assert.ok(errs["ri-1.damageReasonDetail"]);

  const prog = summarizeReturnLineProgress([
    { approvedQuantity: 5, receivedQuantity: 5 }, // chai
    { approvedQuantity: 1.5, receivedQuantity: 0.5 }, // kg
  ]);
  assert.equal(prog.completedLines, 1);
  assert.equal(prog.totalLines, 2);
  assert.equal(prog.computedStatus, "PARTIAL");
});
```

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `node --experimental-strip-types --test web/tests/return-helpers.test.mts`
Expected: FAIL (`Cannot find module`).

- [ ] **Step 3: Implement `return-api.ts`, `return-helpers.ts`, `return-receive-drawer.tsx`, `return-incident-modal.tsx`, `return-receipt-detail-drawer.tsx`, `returns-tab.tsx` và nối vào `ledger-tab.tsx`, `owner-alerts-bar.tsx`, `screen.tsx`**
  - `return-receive-drawer.tsx`:
    - Hộp nhắc nổi bật: "Hàng chưa được Sales duyệt hoặc chưa rõ tình trạng phải để riêng và ghi nhãn nguyên nhân chờ — không nhập vào phiếu này" (`T03`, `T12`).
    - Dùng `SubmissionState` + `InflightRecoveryStore` (`F08`, `V2-01`, `V3-01`, `V3-02`): chỉ lưu `InflightRecoveryRecord` tối giản (chỉ gồm `returnId`, `lines[{returnItemId, receivedQuantity, damagedQuantity, damageReasonCode, damageReasonDetail}]`, `note` — không lưu thông tin khách/nháp trước khi bấm gửi) ngay trước khi bấm Gửi theo `(tenantId, userId, CONFIRM_RETURN_RECEIPT, returnId)`. Khi timeout chuyển `UNCERTAIN_LOCKED` khóa sửa form; sau reload, lookup `GET /api/inventory/operations/CONFIRM_RETURN_RECEIPT/{key}` trả `NOT_FOUND`/`PROCESSING` vẫn giữ khóa sửa và cho bấm **"Thử lại đúng lệnh cũ"** gửi lại đúng `(requestKey, canonicalPayload)` đã khớp `payloadHash`. Khi nhận `rejectionClass === "IDEMPOTENCY_CONFLICT"` chuyển `CONFLICT_LOCKED` (không xoay khóa) và tra cứu trạng thái gốc. Chỉ mở sửa & xoay khóa mới sau `DEFINITIVE_BUSINESS_REJECTION` hoặc lookup `FAILED`.
  - `return-incident-modal.tsx`: báo sai số lượng hoặc sai phân loại (`T14`, dùng `SubmissionState` + `InflightRecoveryStore` với `operationType = REPORT_RETURN_DISCREPANCY`), sau khi ghi nhận hiện nút **"Mở kiểm kê cho sản phẩm này"** chuyển sang tab Kiểm kê mang theo `sourceIncidentTarget` (`F12`).
  - `ledger-tab.tsx` & `return-receipt-detail-drawer.tsx`:
    - Thêm tab con thứ 3 **"Phiếu nhận trả (gồm hàng hỏng)"** gọi `GET /api/inventory/return-receipts`, phân biệt rõ nhãn "Không tăng tồn (hỏng 100%)" với dòng có `RETURN_IN`, bấm mở `ReturnReceiptDetailDrawer` bằng `receiptId`/`receiptCode` (`F11`) hiển thị đầy đủ hàng bán được/hỏng, lý do hỏng, sự cố `T14` và liên kết kiểm kê đúng quyền (`F12`).
  - Component test cases (chạy khi chốt `XN-FE-TEST`):
    - *Case 4A:* Render tab "Phiếu nhận trả" với 1 phiếu hỏng 100% (`sellable=0, damaged=2`) → hiển thị nhãn "Không tăng tồn (hỏng 100%)" và mở được chi tiết phiếu bằng `receiptCode`.

- [ ] **Step 4: Chạy toàn bộ checks FE**

Run: `node --experimental-strip-types --test web/tests/*.test.mts && npm --prefix web run lint && npm --prefix web run build`
Expected: Tất cả PASS.

- [ ] **Step 5: Commit** (`feat(web): implement return receiving UI, 100%-damaged receipt history, and T14-to-count navigation`)

---

### Task 5: Kiểm thử Hồi quy Toàn bộ Hệ thống & Xác minh DB 4 Bước (`F20`)

**Files:**
- Modify: `infra/postgres/checks/smoke_inventory.psql` (chỉ mở rộng nếu được duyệt; giữ nguyên 11 assertions baseline)
- Create: `docs/plans/verification-checklist.md` (chỉ tạo khi chạy nghiệm thu thực tế sau phê duyệt)

- [ ] **Step 1: Xác minh DB đúng trình tự tăng dần trên PostgreSQL cục bộ (`F20`, `V3-07`)**
  Tuyệt đối **không** chạy toàn bộ migration `002..005` trước rồi mới chạy các script `verify_inventory_002..004.psql` (vì mỗi script kiểm tra chính xác số bảng của phiên bản tương ứng). Thực hiện theo đúng thứ tự sau:
  1. **Baseline trước migration:** Khởi tạo DB sạch → chạy `verify.psql` (Product **2** bảng, Inventory **11** bảng) và `smoke.psql`.
  2. **Từng bước migration + verify tương ứng:**
     - Áp dụng `product_db/002_product_spec_extensions.sql` → chạy ngay `verify_product_002.psql` (**7 bảng `public`**) → `product_db/003_product_attempt_actor_id.sql` → `verify_product_003.psql`.
     - Áp dụng `inventory_db/002_inventory_vouchers_and_alerts.sql` → chạy ngay `verify_inventory_002.psql` (**14 bảng `public`**).
     - Áp dụng `inventory_db/003_inventory_alerts_shared_schema.sql` → chạy ngay `verify_inventory_003.psql` (**14 bảng `public`**).
     - Áp dụng `inventory_db/004_stock_count_sessions.sql` → chạy ngay `verify_inventory_004.psql` (**15 bảng `public`**).
     - Áp dụng `inventory_db/005_sales_reconciliation.sql` → chạy ngay `verify_inventory_005.psql` (**16 bảng `public`**).
     - Áp dụng `inventory_db/006_return_receiving_incidents.sql` → chạy ngay `verify_inventory_006.psql` (**17 bảng `public`**).
  3. **Idempotent re-run & smoke cuối:** Chạy lại toàn bộ file migration `product_db/002..003` và `inventory_db/002..006` lần 2 (bỏ qua sạch qua `ragpos_meta.schema_migrations`, không lỗi, không backfill trùng, không giảm `product_sku_sequences`) → chạy kiểm chứng schema đích cuối (`verify_product_003.psql` + `verify_inventory_006.psql`) → chạy `smoke_inventory.psql` và các PostgreSQL integration tests kiểm chứng mọi constraint/trigger mới (không coi `smoke.psql` baseline là bằng chứng đủ cho các constraint mới).
  4. **Bảo toàn dữ liệu legacy trên DB có sẵn dữ liệu:** Khởi tạo DB baseline, nạp dữ liệu tiền-migration hỗn hợp (`products` có SKU nhập tay/SKU số > 18 chữ số/barcode `00A1`, `inventory_balances`, `stock_transactions`, `stock_counts` có `count_session_id` dùng chung giữa nhiều sản phẩm/tenant `V3-07B` — bật `REMAP` tường minh khi cần, `stock_reservations`, `return_receipts` cũ có hỏng 1 phần/toàn bộ/thiếu `condition_note` `V2-09`) → áp dụng tuần tự `002..006` kèm verify từng bước → kiểm tra 100% dữ liệu cũ được bảo toàn, backfill chính xác và dữ liệu mới sai ràng buộc bị từ chối.

- [ ] **Step 2: Chạy toàn bộ Backend Unit + MockMvc + PostgreSQL Integration Tests**

Run:
```bash
PRODUCT_TEST_JDBC_URL=... bash services/product-service/mvnw -f services/product-service/pom.xml -B verify
INVENTORY_TEST_JDBC_URL=... bash services/inventory-service/mvnw -f services/inventory-service/pom.xml -B verify
bash services/api-gateway/mvnw -f services/api-gateway/pom.xml -B verify
```
Expected: `BUILD SUCCESS` trên cả 3 service.

- [ ] **Step 3: Chạy toàn bộ Frontend Checks**

Run: `node --experimental-strip-types --test web/tests/*.test.mts && npm --prefix web run lint && npm --prefix web run build`
(Kèm `npm --prefix web run test:components` sau khi chốt `XN-FE-TEST`.)
Expected: PASS 100%.

- [ ] **Step 4: Kiểm thử tích hợp liên service (sau khi nhóm Auth, Order/POS, Payment hoàn tất hợp đồng XN)**
  - Kiểm thử E2E thực tế 4 vai trò (`OWNER`, `MANAGER`, `WAREHOUSE_STAFF`, `SALES_STAFF`) + `SYSTEM_ADMIN` + cách ly tenant A/B qua đường đi thật FE → Gateway → Auth/Product/Inventory/Order/Payment.
  - Đối chiếu mục tiêu phi chức năng (chỉ khi nhóm đã chốt phạm vi đo ở `XN-NFR`).

---

## Acceptance Criteria & Verification

- [ ] **Kiểm chứng nội bộ Inventory:** Toàn bộ `FR-INV10` (`T01–T15`), `F10` (nhận nhiều đợt khi `status=PROCESSING`), `F11` (truy vết phiếu hỏng 100%), `F12` (liên kết 2 chiều `T14` ↔ kiểm kê) và `FR-INV07` đầy đủ đều pass unit + `MockMvc` + Postgres + FE tests.
- [ ] **Điều kiện nghiệm thu liên service:** `FR-INV10` chỉ được đánh dấu hoàn tất toàn diện sau khi kiểm thử tích hợp thật với `order-service` qua `XN-ORDER-06` (không chỉ dựa trên mock).
- [ ] Xác minh DB 4 bước (`F20`) xanh trên cả DB sạch lẫn DB có dữ liệu sẵn.
- [ ] Không còn code Product/Inventory nào phụ thuộc `DemoProvider`.
