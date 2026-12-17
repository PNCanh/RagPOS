# Phase 2 · Stock Count & Adjustment (Frontend) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.
> **Trạng thái (Đợt 13):** *Implemented*, *Verified internally* (Node unit tests, Vitest component & D11-05 recovery tests, contract tests, TypeScript, ESLint, Next.js build) & *Verified UI via mock* (Desktop `1280x800` & Mobile `390x844` qua mock test harness, bao gồm kiểm chứng sửa responsive trên mobile). Chạy FE–BE live với Postgres ở Đợt 13: *Blocked by environment*; *Pending external integration:* Auth thật (`XN-AUTH-05`), Order/POS (`XN-ORDER-05`), Return `T14` (Plan 07), và `AppShell` dùng chung (`XN-FE-SHELL`). Chưa đưa code Plan 06/07 vào nhánh Phase 2.
> **Lưu ý Next.js 16 (`web/AGENTS.md`):** Đọc hướng dẫn cục bộ tại `web/node_modules/next/dist/docs/` trước khi viết code.

**Goal:** Xây dựng giao diện Kiểm kê & Duyệt chênh lệch trong `/inventory` kết nối trực tiếp API Plan 04, đáp ứng đầy đủ `FR-INV04`, `FR-INV05`, 25 quyết định kiểm kê (`SC01–SC25`), retry gia hạn an toàn (`F14`), máy trạng thái chống lặp `F08` và tiếp nhận tham chiếu sự cố trả hàng `T14` (`F12`).

**Architecture:** Bổ sung tab "Kiểm kê" (cho người có `inventory.count`, `inventory.adjust.approve` hoặc `inventory.history.read`) vào `web/features/inventory/screen.tsx`, chia 3 khu vực rõ ràng theo quyền: (1) Đếm hàng & Phiên đang mở, (2) Chờ duyệt điều chỉnh (Chủ hộ), (3) Lịch sử kiểm kê & yêu cầu. Tách toàn bộ logic đồng hồ đếm ngược, khóa `Idempotency-Key` gia hạn theo bước `(sessionId, extensionCount)` (`F14`), ẩn/hiện `S` & `Δ` và tính cờ quá hạn `> 3 ngày` thành pure TS helper để test bằng `node --experimental-strip-types --test`, kèm test hành vi React component (`XN-FE-TEST`).

**Tech Stack:** Next.js 16.3.5, React 19.2.8, TypeScript 5, Tailwind CSS v4, Node 22 (`node --experimental-strip-types --test`).

**Spec:** [`docs/requirements/product-inventory-spec.md`](../requirements/product-inventory-spec.md) (§6 Phiên đếm và điều chỉnh, §8, §9) · Phụ thuộc: Plan 03, Plan 04.

## Global Constraints

- **Blind count (`SC08`, `SC09`):** Trong bước đếm, **không hiển thị `S` tại mốc và `Δ`** cho tới khi người dùng nhập số thực đếm hợp lệ và gọi `POST .../preview`. Sửa lại số đếm xóa preview cũ và yêu cầu kiểm tra lại trước khi gửi.
- **Hướng dẫn hàng hỏng & hàng mới giao (`SC20`, `SC23`):** Hiển thị ghi chú trực quan: "Chỉ đếm hàng còn bán được; để riêng hàng mới giao, không tính vào số đếm."
- **Khôi phục phiên sau đóng trang/mất mạng (`SC06`, `SC10`):** Khi mở `/inventory` hoặc tab Kiểm kê, gọi `GET /api/inventory/counts/sessions/active`; nếu có phiên `OPEN` của chính mình thì hiện banner & nút **"Tiếp tục kiểm kê"** với `expiresAt` từ server (không reset đồng hồ). Sau khi gửi xong hiện nút **"Kiểm kê sản phẩm tiếp theo"**.
- **Retry gia hạn an toàn (`F14`, `SC02`, `SC07`):** Sinh khóa cố định theo bước `extend:{sessionId}:step:{extensionCount + 1}` và khóa nút gia hạn trong trạng thái `UNCERTAIN_LOCKED` khi gặp lỗi mạng/timeout — bấm thử lại dùng **đúng khóa cũ** (hoặc tải lại phiên hiện hành), không tiêu lượt gia hạn thứ 2. Chỉ sau khi `extensionCount` tăng từ `0 → 1` thì lượt gia hạn mới thực sự mới dùng `step:2`.
- **Duyệt từng yêu cầu (`SC12`, `SC14`, `SC18`):** Không có nút duyệt hàng loạt, không cho sửa `Δ`; hiện thời gian chờ và đánh dấu nổi bật khi `isOverdue === true` (`> 3 ngày`); nút **"Duyệt và xem yêu cầu tiếp theo"** chỉ chuyển sau khi API duyệt trả thành công.
- **Liên kết sự cố trả hàng `T14` (`F12`):** Khi mở kiểm kê từ sự cố `T14` (Plan 07), hiển thị rõ mã phiếu nhận trả / mã sự cố được tham chiếu và ghi chú: "Kiểm kê chỉ điều chỉnh tồn kho, không tự sửa hạn mức trả, số thực nhận hoặc tiền hoàn."

## Review Focus

1. **Ẩn `S` và `Δ` trước khi nhập thực đếm (`SC08`, `SC09`):** Mở phiên đếm mới → DOM không chứa `S` hay `Δ`; nhập số âm/sai scale → báo lỗi tại ô nhập, vẫn không hiện `S`; nhập `95` hợp lệ → gọi `preview`, hiện `S = 100`, `Δ = −5` và mở chọn lý do (test ở Task 1 & Task 2).
2. **Retry gia hạn sau timeout không tiêu lượt thứ 2 (`F14`, `SC02`, `SC07`):** Lần gia hạn 1 dùng `Idempotency-Key = extend:{id}:step:1`; nếu timeout, chuyển `UNCERTAIN_LOCKED` và nút "Thử lại gia hạn" gửi đúng `extend:{id}:step:1`; khi thành công `extensionCount = 1` và `expiresAt = +10m`; lần gia hạn 2 dùng `extend:{id}:step:2`; khi `extensionCount === 2` hoặc hết giờ nút bị khóa hoàn toàn (test ở Task 1 & Task 2).
3. **Chủ hộ duy nhất đếm lệch (`SC05`):** Khi `submit` trả `approvalBlockedReason === "NO_OTHER_OWNER_APPROVER"` → hiện thông báo rõ đã lưu kết quả và mở khóa giao dịch nhưng chưa tạo yêu cầu điều chỉnh, cần nhân viên kho tự đếm lại khi muốn điều chỉnh (test ở Task 2).
4. **"Duyệt và xem yêu cầu tiếp theo" dừng lại khi `409 ADJUSTMENT_BELOW_RESERVED` (`SC14`, `SC15`, `SC18`):** Khi duyệt trả `409`, giữ nguyên mục đang xem, cập nhật `S`/`R` mới nhất để Chủ hộ xử lý hoặc từ chối, không tự nhảy sang yêu cầu kế tiếp (test ở Task 3).
5. **Rút yêu cầu, Kiểm kê lại & Sự cố `T14` giữ liên kết (`SC04`, `SC13`, `F12`):** Rút `PENDING` (bắt buộc lý do) hoặc lọc `REJECTED` → nút **"Kiểm kê lại"** truyền `recountOfAdjustmentId`; mở kiểm kê từ sự cố `T14` truyền `sourceIncidentId`; nhân viên không thấy phiên/yêu cầu của người khác (test ở Task 4).

---

## File Structure

- **API & Helpers (`web/features/inventory/`):**
  - Create: `web/features/inventory/count-api.ts` (gọi `/api/inventory/counts/**` và `/api/inventory/adjustments/**`)
  - Create: `web/features/inventory/count-helpers.ts` (pure TS không dùng `@/`: đồng hồ `expiresAt`, `buildExtendRequestKey(sessionId, extensionCount)`, `canExtendSession`, `formatWaitingDuration`, `validateCountReason`)
- **UI Components (`web/features/inventory/`):**
  - Create: `web/features/inventory/count-session-panel.tsx` (mở phiên mới, banner "Tiếp tục kiểm kê", đồng hồ + gia hạn `F14` + hủy phiên, nhập thực đếm ẩn `S`/`Δ`, `SubmissionState` `F08`, hỗ trợ `recountOfAdjustmentId` & `sourceIncidentId` `F12`)
  - Create: `web/features/inventory/adjustment-queue-panel.tsx` (danh sách `PENDING` cho Chủ hộ, đánh dấu quá 3 ngày, duyệt từng yêu cầu, "Duyệt và xem yêu cầu tiếp theo", từ chối bắt buộc lý do)
  - Create: `web/features/inventory/count-history-panel.tsx` (lịch sử phiên & yêu cầu lọc theo trạng thái, Chủ hộ hủy phiên người khác có lý do, người gửi rút yêu cầu có lý do, nút "Kiểm kê lại", hiển thị liên kết sự cố `T14` nếu có)
  - Create: `web/features/inventory/stock-count-tab.tsx` (shell 3 phân vùng của tab Kiểm kê theo quyền)
  - Modify: `web/features/inventory/balance-tab.tsx` (hiển thị nhãn "Đang kiểm kê" và cảnh báo "Tồn thực tế có thể thấp hơn ghi nhận" cho `hasPendingNegativeAdjustment`, nút bắt đầu/tiếp tục kiểm kê)
  - Modify: `web/features/inventory/screen.tsx` (thêm tab Kiểm kê, truyền `sourceIncidentTarget` từ Plan 07, hiện banner "Tiếp tục kiểm kê")
- **Tests (`web/tests/`):**
  - Create: `web/tests/count-helpers.test.mts`
  - Create (khi chốt `XN-FE-TEST`): `web/tests/components/stock-count.test.tsx`

---

### Task 1: API Client & Pure Helpers cho Kiểm kê (`count-api.ts`, `count-helpers.ts`, `F14`)

**Files:**
- Create: `web/features/inventory/count-api.ts`
- Create: `web/features/inventory/count-helpers.ts`
- Test: `web/tests/count-helpers.test.mts`

**Interfaces:**
- Consumes: `apiRequest`, `web/types/product-inventory.ts` (bổ sung `CountSessionItem`, `CountPreviewResponse`, `AdjustmentRequestItem`).
- Produces:
  - `getRemainingSeconds(expiresAt: string, nowMs: number)` -> `number` (`>= 0`).
  - `buildExtendRequestKey(sessionId: string, currentExtensionCount: number)` -> `string` (`extend:${sessionId}:step:${currentExtensionCount + 1}` — ổn định tuyệt đối khi retry sau timeout theo `F14`).
  - `canExtendSession(session: { status: string; extensionCount: number; maxExtensions: number; expiresAt: string }, nowMs: number)` -> `boolean`.
  - `validateCountReason(delta: number, reasonCode: string, reasonDetail: string)` -> `string | null`.
  - `formatWaitingDuration(createdAt: string, nowMs: number)` -> `{ label: string; isOverdue: boolean }`.

- [x] **Step 1: Viết failing unit test `web/tests/count-helpers.test.mts`**

```ts
import test from "node:test";
import assert from "node:assert/strict";
import {
  buildExtendRequestKey,
  canExtendSession,
  validateCountReason,
  formatWaitingDuration,
} from "../features/inventory/count-helpers.ts";

test("produces deterministic per-step extend key for timeout retry and enforces max 2 extensions", () => {
  assert.equal(buildExtendRequestKey("sess-1", 0), "extend:sess-1:step:1");
  assert.equal(buildExtendRequestKey("sess-1", 0), "extend:sess-1:step:1");
  assert.equal(buildExtendRequestKey("sess-1", 1), "extend:sess-1:step:2");

  const now = Date.parse("2026-12-13T09:10:00Z");
  assert.equal(canExtendSession({ status: "OPEN", extensionCount: 0, maxExtensions: 2, expiresAt: "2026-12-13T09:15:00Z" }, now), true);
  assert.equal(canExtendSession({ status: "OPEN", extensionCount: 2, maxExtensions: 2, expiresAt: "2026-12-13T09:35:00Z" }, now), false);
  assert.equal(canExtendSession({ status: "OPEN", extensionCount: 1, maxExtensions: 2, expiresAt: "2026-12-13T09:10:00Z" }, now), false);
});

test("validates discrepancy reason and strictly >3 days overdue threshold", () => {
  assert.equal(validateCountReason(0, "", ""), null);
  assert.equal(validateCountReason(-5, "UNKNOWN", ""), null);
  assert.ok(validateCountReason(-5, "OTHER", "   "));

  const created = "2026-12-10T09:00:00Z";
  assert.equal(formatWaitingDuration(created, Date.parse("2026-12-13T09:00:00Z")).isOverdue, false);
  assert.equal(formatWaitingDuration(created, Date.parse("2026-12-13T09:01:00Z")).isOverdue, true);
});
```

- [x] **Step 2: Chạy test xác nhận FAIL**

Run: `node --experimental-strip-types --test web/tests/count-helpers.test.mts`
Expected: FAIL (`Cannot find module`).

- [x] **Step 3: Implement `count-api.ts` và `count-helpers.ts`**

- [x] **Step 4: Chạy test xác nhận PASS**

Run: `node --experimental-strip-types --test web/tests/count-helpers.test.mts`
Expected: PASS (2/2 tests).

- [x] **Step 5: Commit** (`feat(web): implement stock count API client, helpers, and contract validation`)

---

### Task 2: Màn hình Đếm hàng & Vòng đời Phiên (`count-session-panel.tsx`)

**Files:**
- Create: `web/features/inventory/count-session-panel.tsx`

**Interfaces:**
- Consumes: `count-api.ts`, `count-helpers.ts`, `submission-guard.ts`, `web/features/inventory/api.ts`.
- Produces: `<CountSessionPanel activeSession recountTarget sourceIncidentTarget onSessionChanged onOpenNext />`.

- [x] **Step 1: Implement `count-session-panel.tsx`**
  - Khi có `sourceIncidentTarget`: tự chọn sẵn sản phẩm của sự cố, hiển thị banner tham chiếu mã phiếu nhận trả/sự cố và nhắc kiểm kê chỉ sửa `S` (`F12`).
  - Khi có phiên `OPEN`:
    - Đồng hồ đếm ngược từ `expiresAt`, hiển thị `extensionCount / 2`; nút **"Gia hạn (+10 phút)"** dùng `buildExtendRequestKey(session.sessionId, session.extensionCount)` + `SubmissionState` + `InflightRecoveryStore` (`operationType = EXTEND_COUNT_SESSION`, `resourceScopeId = sessionId`, khi lỗi mạng giữ `UNCERTAIN_LOCKED` và cho bấm "Thử lại gia hạn / Kiểm tra phiên" với cùng khóa kể cả sau reload — không bao giờ tiêu lượt thứ 2 `F14`, `V3-01`).
    - Khi đồng hồ về `00:00` hoặc BE trả `409 SESSION_EXPIRED`: khóa nút gửi/gia hạn, hiển thị rõ phiên đã hết hạn và nút mở phiên mới.
    - **Blind count (`SC08`, `SC09`):** không hiển thị `S` hay `Δ` trước khi `POST .../preview` thành công; sửa số đếm xóa preview cũ.
    - Khi gửi (`POST .../submit`) dùng `SubmissionState` + `InflightRecoveryStore` (`V2-01`, `V3-01`, `V3-02`): ngay trước khi bấm Gửi, lưu `InflightRecoveryRecord` tối giản (`{ actualQuantity, reasonCode, reasonDetail, note }`) theo `(tenantId, userId, SUBMIT_COUNT, sessionId)`; khi timeout chuyển `UNCERTAIN_LOCKED` (khóa ô số thực đếm và lý do). Sau reload trang, kiểm tra `GET /api/inventory/operations/SUBMIT_COUNT/{key}` — nếu `NOT_FOUND`/`PROCESSING` vẫn giữ khóa sửa và cho bấm **"Thử lại đúng lệnh cũ"** gửi lại đúng `(requestKey, canonicalPayload)` đã khớp `payloadHash`. Nếu nhận `rejectionClass === "IDEMPOTENCY_CONFLICT"` chuyển `CONFLICT_LOCKED` (không xoay khóa) và tra cứu trạng thái gốc. Chỉ mở sửa & xoay khóa mới sau lỗi có `rejectionClass === "DEFINITIVE_BUSINESS_REJECTION"` hoặc lookup trả `FAILED`. Hiển thị rõ 3 kết quả (`Δ = 0`, đã tạo `PENDING`, hoặc `NO_OTHER_OWNER_APPROVER`) và nút **"Kiểm kê sản phẩm tiếp theo"**.
  - Component test cases (chạy khi chốt `XN-FE-TEST`):
    - *Case 2A (Blind count):* Render `CountSessionPanel` với phiên `OPEN` → text "Tồn hệ thống" và "Chênh lệch" không tồn tại trong DOM trước khi nhập số hợp lệ và bấm "Kiểm tra chênh lệch".
    - *Case 2B (Extend timeout retry — `F14`):* Mock `POST .../extend` lần 1 reject timeout, lần 2 trả `200` → khẳng định cả 2 lần gửi cùng header `Idempotency-Key: extend:sess-1:step:1` và kết thúc với `extensionCount = 1`.
    - *Case 2C (Submit reload recovery & conflict — `V3-01`, `V3-02`):* Mock `POST .../submit` mất phản hồi trước khi tới BE → lưu `InflightRecoveryRecord` → reload → lookup `NOT_FOUND` vẫn khóa ô nhập và bấm "Thử lại đúng lệnh cũ" gửi lại đúng `(requestKey, canonicalPayload)` thành công; mock `409 IDEMPOTENCY_CONFLICT` → giữ `CONFLICT_LOCKED`, không xoay khóa.

- [x] **Step 2: Kiểm tra lint**

Run: `npm --prefix web run lint`
Expected: 0 errors.

- [x] **Step 3: Commit** (`feat(web): implement blind stock count session panel with safe extend retry`)

---

### Task 3: Danh sách Chờ duyệt Điều chỉnh cho Chủ hộ (`adjustment-queue-panel.tsx`)

**Files:**
- Create: `web/features/inventory/adjustment-queue-panel.tsx`

**Interfaces:**
- Consumes: `count-api.ts`, `count-helpers.ts`, `submission-guard.ts`.
- Produces: `<AdjustmentQueuePanel currentUserId onProcessed />` (chỉ render khi `isOwner && hasPermission("inventory.adjust.approve")`).

- [x] **Step 1: Implement `adjustment-queue-panel.tsx`**
  - Liệt kê `PENDING` kèm thời gian chờ và badge quá hạn khi `isOverdue === true` (`> 3 ngày`).
  - Chi tiết từng yêu cầu: người gửi, mốc đếm, `S` tại mốc, thực đếm, `Δ` (chỉ đọc), lý do, `S`/`R` mới nhất, `S` dự kiến (`S mới nhất + Δ`), và liên kết sự cố `T14` nếu có.
  - Disable duyệt nếu `requestedBy === currentUserId` hoặc `currentOnHand + delta < currentReserved`; hỗ trợ "Duyệt" (`APPROVE_ADJUSTMENT`), **"Duyệt và xem yêu cầu tiếp theo"** (dừng lại tại chỗ khi gặp `409 ADJUSTMENT_BELOW_RESERVED` hoặc lỗi mạng), và "Từ chối" (`REJECT_ADJUSTMENT`, bắt buộc lý do) — cả hai thao tác ghi đều dùng `SubmissionState` + `InflightRecoveryStore` (`V3-01`, `V3-02`, `V3-03`).
  - Component test case (chạy khi chốt `XN-FE-TEST`):
    - *Case 3A:* Bấm "Duyệt và xem yêu cầu tiếp theo" khi API trả `409 ADJUSTMENT_BELOW_RESERVED` → màn hình giữ nguyên yêu cầu hiện tại, không nhảy sang mục kế tiếp, hiện thông báo xung đột.

- [x] **Step 2: Kiểm tra lint**

Run: `npm --prefix web run lint`
Expected: 0 errors.

- [x] **Step 3: Commit** (`feat(web): implement owner stock adjustment approval queue`)

---

### Task 4: Lịch sử Kiểm kê, Rút/Kiểm kê lại & Tích hợp vào `/inventory`

**Files:**
- Create: `web/features/inventory/count-history-panel.tsx`
- Create: `web/features/inventory/stock-count-tab.tsx`
- Modify: `web/features/inventory/balance-tab.tsx`
- Modify: `web/features/inventory/screen.tsx`

**Interfaces:**
- Consumes: `count-session-panel.tsx`, `adjustment-queue-panel.tsx`, `count-api.ts`.
- Produces: Tab Kiểm kê hoàn chỉnh + cảnh báo trên danh sách tồn kho + nhận điều hướng kiểm kê từ sự cố `T14`.

- [x] **Step 1: Implement `count-history-panel.tsx`, `stock-count-tab.tsx` và cập nhật `balance-tab.tsx`, `screen.tsx`**
  - `count-history-panel.tsx`: danh sách phiên (`OPEN`, `COMPLETED`, `CANCELLED`, `EXPIRED`) và yêu cầu lọc trạng thái (`PENDING`, `APPROVED`, `REJECTED`, `WITHDRAWN`); Chủ hộ hủy phiên `OPEN` của người khác có lý do (`CANCEL_COUNT_SESSION`); người gửi rút `PENDING` có lý do (`WITHDRAW_ADJUSTMENT`, cả hai dùng `SubmissionState` + `InflightRecoveryStore` `V3-01`/`V3-03`); nút **"Kiểm kê lại"** truyền `recountOfAdjustmentId`; hiển thị liên kết `recountOfAdjustmentId`/`supersedesId`/`sourceIncidentId` (nhân viên chỉ thấy bản của mình do BE lọc).
  - `balance-tab.tsx`: nhãn "Đang kiểm kê" khi `isBeingCounted === true`; cảnh báo "Tồn kho có thể thấp hơn ghi nhận (đang chờ duyệt điều chỉnh giảm)" khi `hasPendingNegativeAdjustment === true` (không lộ chi tiết phiên); nút nhanh "Kiểm kê" / "Tiếp tục kiểm kê".
  - `screen.tsx`: gắn tab Kiểm kê và banner nhắc phiên đang mở.

- [x] **Step 2: Chạy toàn bộ checks FE**

Run: `node --experimental-strip-types --test web/tests/*.test.mts && npm --prefix web run lint && npm --prefix web run build`
Expected: Tất cả pure unit tests PASS, `eslint` 0 errors, `next build` thành công.

- [x] **Step 3: Commit** (`feat(web): integrate stock count tab, history, withdraw/recount, and balance warnings`)

---

## Acceptance Criteria & Verification

- [x] Màn hình đếm ẩn hoàn toàn `S` và `Δ` trước khi người dùng nhập số thực đếm hợp lệ (`SC08`, `SC09`).
- [x] Retry gia hạn sau timeout giữ nguyên `Idempotency-Key` theo bước `(sessionId, extensionCount)` và không tiêu lượt thứ 2 (`F14`).
- [x] Tải lại trang giữ nguyên phiên mở, đồng hồ không reset; hết hạn khóa form; Chủ hộ duy nhất thấy thông báo rõ `NO_OTHER_OWNER_APPROVER`.
- [x] Chủ hộ duyệt từng yêu cầu, thấy đánh dấu quá 3 ngày, dừng lại khi `409`; nhân viên rút `PENDING` có lý do và kiểm kê lại giữ liên kết bản cũ.
- [x] `node --experimental-strip-types --test web/tests/*.test.mts`, `vitest run` (bao gồm `stock-count-contract.test.ts` đối chiếu fixture Jackson BE thật), `tsc --noEmit`, `eslint --max-warnings=0`, `next build` và kiểm thử browser E2E trực tiếp trên PG 17.10 cô lập (Desktop & Mobile) đều PASS. *Pending external integration:* Auth `XN-AUTH-05` thật, Order `XN-ORDER-05`, Return `T14` Plan 07, shared `AppShell`.
