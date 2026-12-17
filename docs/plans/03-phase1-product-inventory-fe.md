# Phase 1 · Product & Inventory (Frontend) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.
> **Trạng thái (Đợt 13):** *Implemented*, *Verified internally* (Node unit tests, Vitest component tests, TypeScript, ESLint, Next.js production build) & *Verified UI via mock* (`/inventory` Desktop `1280x800` & Mobile `390x844` qua mock test harness). FE–BE live với Postgres và Auth thật: *Blocked by environment* / *Pending external integration* (`XN-AUTH-01/02`, `XN-GATEWAY-01`, `XN-FE-SHELL`, `XN-FE-ALERTS`).
> **Lưu ý Next.js 16 (`web/AGENTS.md`):** Trước khi viết bất kỳ code Next.js nào, đọc hướng dẫn liên quan trong `web/node_modules/next/dist/docs/`.

**Goal:** Thay thế dữ liệu mẫu `DemoProvider` trong `/inventory` bằng giao diện thật kết nối Product Service và Inventory Service qua `api-gateway`, tách phần Sản phẩm và Tồn kho theo quyền thực tế từ Auth (`GET /api/auth/me`), đáp ứng `FR-PROD01–08`, `FR-INV01–03`, `FR-INV06`, `FR-INV07` (sổ S), `P01–P16`, `K01–K18`, phục hồi tồn đầu `0`/dương và máy trạng thái chống lặp `G3`.

**Architecture:** Giữ nguyên route `/inventory` (`web/app/(workspace)/inventory/page.tsx`) làm điểm vào chính và chia thành các tab theo quyền thực tế (`Sản phẩm`, `Tồn kho`, `Lịch sử kho`; bổ sung tab `Kiểm kê` ở Plan 05 và `Nhận hàng trả` ở Plan 07). Toàn bộ lời gọi HTTP, xử lý `ApiErrorResponse`, phiên đăng nhập thật (`Cookie` / `Bearer` + xử lý `401`/`403`/`503`) và máy trạng thái `Idempotency-Key` (`IDLE → SUBMITTING → REJECTED_EDITABLE | UNCERTAIN_LOCKED`) nằm trong `web/lib/api-client.ts` và `web/lib/submission-guard.ts`. Pure helpers tách riêng không phụ thuộc alias `@/` để chạy trực tiếp được với `node --experimental-strip-types --test`, kết hợp kế hoạch test hành vi React component (`XN-FE-TEST`).

**Tech Stack:** Next.js 16.3.5, React 19.2.8, TypeScript 5, Tailwind CSS v4, `write-excel-file` 4.1.1 (sẵn có), Node 22 (`node --experimental-strip-types --test`).

**Spec:** [`docs/requirements/product-inventory-spec.md`](../requirements/product-inventory-spec.md) (§4, §5, §6, §8, §9) · Phụ thuộc: Plan 01, Plan 02 + `XN-GATEWAY-01`, `XN-FE-SHELL`.

## Global Constraints

- **Không dùng `DemoProvider` làm nguồn dữ liệu thật** cho Product hoặc Inventory; ghép sản phẩm và tồn kho theo `productId`, không ghép theo tên (`§8`).
- **Tách dữ liệu nền theo quyền (`§8`):** Quản lý chỉ có `product.*` tuyệt đối **không** gọi API tồn kho (`GET /api/inventory/**`) ở nền; Nhân viên kho chỉ có `inventory.*` không thấy form tạo/sửa sản phẩm hoặc nút xuất Excel Product.
- **KPI không cộng lẫn đơn vị (`§8`):** Đếm số mã sản phẩm, số mã dưới ngưỡng, số mã hết hàng/đã giữ hết; **không** cộng `chai` với `kg`/`lít`.
- **Không thay dữ liệu thiếu bằng `0` (`§8`, `F01`):** Khi `balanceInitialized === false` hoặc nguồn kho lỗi, hiển thị trạng thái "Chưa đồng bộ số dư kho" / "Không tải được dữ liệu kho" kèm nút thử lại, **không** hiển thị `0` giả.
- **Máy trạng thái chống lặp & phục hồi sau reload an toàn (`G3`, `K02–K03`, `F08`, `V2-01`, `V3-01`, `V3-02`):**
  - **Không** phân loại máy móc theo HTTP status code (`400`/`403`/`404`/`409`). Đọc đúng 5 giá trị `rejectionClass` từ `ApiErrorResponse`:
    - `DEFINITIVE_BUSINESS_REJECTION` (lỗi validate/nghiệp vụ dứt điểm trước khi ghi): **chỉ** trạng thái này (hoặc lookup trả `FAILED` bền vững) mới xóa recovery record, chuyển `REJECTED_EDITABLE` và sinh `requestKey` mới ở lần gửi tiếp theo.
    - **`IDEMPOTENCY_CONFLICT` (`V3-02`):** **tuyệt đối không mở khóa form hay xoay `requestKey`!** Chuyển sang `CONFLICT_LOCKED`, giữ nguyên `requestKey` & `InflightRecoveryRecord` gốc, báo rõ *"Nội dung gửi lại không khớp với thao tác gốc"*, và tự động gọi lookup `GET /api/.../operations/{operationType}/{requestKey}` (theo quyền) để xác định kết quả thật của thao tác gốc (`SUCCEEDED` → `RESOLVED_SUCCEEDED`; `PROCESSING` → `UNCERTAIN_LOCKED`; `FAILED` → mới mở `REJECTED_EDITABLE`; `403`/`404` do khóa thuộc người khác hoặc mất quyền → giữ `CONFLICT_LOCKED`, không tự xoay khóa).
    - `IN_PROGRESS` (`409 IDEMPOTENCY_IN_PROGRESS`) & `TRANSIENT_OR_UNCERTAIN` (network error, timeout, `5xx`, phản hồi không xác định): chuyển `UNCERTAIN_LOCKED`, khóa chỉnh sửa và giữ nguyên `(requestKey, canonicalPayload, payloadHash)`.
    - `AUTH_OR_PERMISSION` (`401` hết phiên → `SESSION_EXPIRED_UNCERTAIN`; `403` bị thu hồi quyền khi đang phục hồi → `PERMISSION_REVOKED_UNCERTAIN`): giữ nguyên `InflightRecoveryRecord`, không tự xoay khóa.
  - **Phân tách dữ liệu lưu (Memory vs `sessionStorage` vs Backend) & đường thoát sau reload (`V3-01`):**
    - *Memory (React state):* dữ liệu người dùng đang gõ trên form — **tuyệt đối không lưu trước khi bấm Gửi** (tuân thủ `K02`/`T07–T08`, không biến thành tính năng lưu phiếu nháp).
    - *`sessionStorage` (chỉ ghi ngay TRƯỚC khi gọi `fetch()` lúc bấm Gửi, chỉ sống trong tab):* lưu `InflightRecoveryRecord` theo khóa `ragpos:inflight-op:${tenantId}:${userId}:${operationType}:${resourceScopeId ?? "global"}` gồm `{ schemaVersion: 1, tenantId, userId, operationType, resourceScopeId, requestKey, payloadHash, canonicalPayload, summaryLabel, startedAt }`, trong đó `canonicalPayload` chỉ chứa trường nghiệp vụ tối thiểu để replay (ví dụ `productId`, `quantity`, `reasonCode`, `note`...) — **tuyệt đối không** lưu token, mật khẩu, thông tin khách hàng hay dữ liệu nhạy cảm.
    - *Backend (`operation_requests`):* lưu `tenant_id`, `operation_type`, `request_key`, `request_hash`, `actor_user_id`, `status`, `result_data`, `error_message`.
    - *Thời điểm xóa `InflightRecoveryRecord`:* xóa ngay khi đạt kết quả cuối (`2xx` / `RESOLVED_SUCCEEDED` / `DEFINITIVE_BUSINESS_REJECTION` / lookup `FAILED`) hoặc khi người dùng đăng xuất chủ động. Khi đổi tài khoản hoặc đổi hộ, mọi bản ghi khác `(tenantId, userId)` bị ẩn và không thể truy cập.
    - *Phục hồi sau reload khi backend chưa nhận request (lookup `NOT_FOUND`):* FE tự kiểm tra lookup trước → nếu `NOT_FOUND` hoặc `PROCESSING` **vẫn giữ `UNCERTAIN_LOCKED`** (không mở khóa sửa, không xoay khóa mới), nhưng vì còn `canonicalPayload` đã xác minh khớp `payloadHash`, người dùng có thể bấm **"Thử lại đúng lệnh cũ"** để replay chính `(requestKey, canonicalPayload)`. Nếu transaction gốc đã/đang commit, unique index PostgreSQL tuần tự hóa trả đúng kết quả gốc (0 trùng); nếu backend chưa từng nhận, lệnh replay thực thi 1 lần và trả `2xx` hoặc `DEFINITIVE_BUSINESS_REJECTION`, đảm bảo **không bao giờ kẹt khóa vô thời hạn**. Trường hợp hi hữu mất/hỏng `canonicalPayload` nhưng còn `payloadHash` (`RECOVERY_PAYLOAD_MISSING`): chỉ cho phép replay nếu người dùng nhập lại đúng nội dung có hash chuẩn hóa trùng khớp `payloadHash` (nếu lệch báo `PAYLOAD_HASH_MISMATCH` và hướng dẫn kiểm tra sổ kho trước khi thao tác mới).
- **Excel (`FR-PROD08`, `P16`):** Dùng `downloadExcel` (`write-excel-file/browser`) xuất toàn bộ kết quả lọc từ `GET /api/products/export`; đúng 8 cột Product; giữ số `0` đầu (`0012`) và chống công thức (`=SUM(...)`).
- **Không tự ý sửa shared FE của nhóm khác (`F07`, `F16`):** Không sửa toàn bộ `web/components/app-shell.tsx` hay các trang ngoài `/inventory`; ghi rõ dependency và tiêu chí phối hợp với nhóm shared FE.

## Review Focus

1. **Phục hồi trọn vẹn sau timeout/reload & xử lý `IDEMPOTENCY_CONFLICT` (`G3`, `F08`, `V2-01`, `V3-01`, `V3-02`):** Gửi phiếu nhập bị mất trước khi tới BE → lưu `InflightRecoveryRecord` vào `sessionStorage` đúng lúc bấm gửi → reload → lookup trả `NOT_FOUND` vẫn giữ `UNCERTAIN_LOCKED`, bấm "Thử lại đúng lệnh cũ" gửi lại đúng `(requestKey, canonicalPayload)` đã xác minh khớp `payloadHash` để thoát khóa an toàn không tạo phiếu trùng; nếu nhận `409 IDEMPOTENCY_CONFLICT` chuyển `CONFLICT_LOCKED` (không mở khóa, không xoay khóa mới) và tra cứu trạng thái gốc theo quyền (test ở Task 1 & Task 6).
2. **Phục hồi khởi tạo tồn `0`/dương từ cả `RETRY_REQUIRED` lẫn `FAILED` (`FR-PROD06`, `F01`, `F02`, `V2-02`, `V2-06`):** Quản lý chỉ có `product.read`/`product.manage` tạo sản phẩm với tồn `0` bị lỗi → thấy badge trạng thái và nút "Thử lại khởi tạo số dư" (`product.manage`, đề xuất `XN-AUTH-06`, không cần `inventory.stock_in`), không phát sinh request `GET /api/inventory/balances` ở nền; sản phẩm có `initialStockStatus = FAILED` vẫn hiển thị rõ nguyên nhân lỗi và nút "Thử lại sau khi khắc phục" ở cả danh sách lẫn chi tiết (test ở Task 3 & Task 4).
3. **Hành vi máy quét barcode theo đơn vị (`K14`):** Trong phiếu nhập/xuất, quét mã hàng `chai` (`scale=0`) 2 lần → 1 dòng số lượng `2`; quét mã `kg` (`scale=3`) → thêm/chọn dòng và focus ô số lượng, không cộng 1; nhập `1.25` rồi quét lại mã `kg` → giữ nguyên `1.25`, không cộng thành `2.25` và không tạo dòng mới (test ở Task 5 & Task 6).
4. **Cảnh báo Chủ hộ toàn workspace & bền vững offline (`K08`, `R15`, `R17`, `T11`, `T14`, `F06`, `F07`):** Hiển thị đủ 5 loại cảnh báo từ `GET /api/inventory/alerts?unacknowledgedOnly=true`, lưu bền vững khi Chủ hộ ngoại tuyến và hiện ngay khi đăng nhập lại, cho xác nhận đã xem; tách thành component `<OwnerAlertsBar />` có thể gắn cả trong `/inventory` lẫn trong `WorkspaceLayout` sau khi chốt `XN-FE-ALERTS` (test ở Task 6).
5. **Rủi ro lệch quyền giữa `AppShell` demo và `/inventory` phiên thật (`F15`, `F16`):** `web/components/app-shell.tsx` hiện vẫn dùng `useDemo().role`; người dùng truy cập trực tiếp `/inventory` với phiên thật từ `/api/auth/me` vẫn phải được phân quyền đúng theo `permissions` thật, đồng thời ghi rõ dependency để đồng bộ menu `AppShell` với nhóm shared FE (test ở Task 1 & Task 7).

## Điểm chưa chốt & Dependency liên nhóm (KHÔNG tự quyết định thay)

- `[CẦN CHỐT - XN-GATEWAY-01]` **Luồng FE–Auth–Gateway (`F15`):** `authentication-service` đã có `AuthCookieService` cấp `HttpOnly` cookie `ragpos_access_token` (`Path=/`, `SameSite=Lax`) và chấp nhận cả `Authorization: Bearer`, nhưng `api-gateway` hiện **chưa** có route `/api/auth/**`. Cần chốt 1 trong 2 phương án với nhóm Auth/Gateway:
  - *Đề xuất A (Khuyến nghị — tránh lỗi CORS cookie `SameSite=Lax`):* Dùng Next.js `rewrites` (hoặc Route Handler proxy) chuyển `/api/:path*` → `${API_GATEWAY_URL}/api/:path*` cùng origin `localhost:3000`, và thêm route `/api/auth/**` trên `api-gateway`.
  - *Đề xuất B:* FE gọi thẳng `${NEXT_PUBLIC_API_BASE_URL}` (`http://localhost:8080`) với `credentials: "include"` + cấu hình CORS (`allowCredentials = true`, exact origin `http://localhost:3000`) trên `api-gateway` + thêm route `/api/auth/**`.
- `[CẦN CHỐT - XN-FE-SHELL]` **Phối hợp `AppShell` (`F16`):** `web/components/app-shell.tsx` đang đọc `role` và `stores` từ `useDemo()`. Cần nhóm shared FE thay nguồn `role` của thanh điều hướng sang `useAuthSession()` để tránh menu hiển thị vai trò demo khác với quyền thật trong `/inventory`.
- `[ĐÃ CHỐT - XN-DESIGN-01]` **Kênh và độ trễ cảnh báo Chủ hộ phạm vi workspace (`F07`):** Lưu cảnh báo bền vững trong `inventory_alerts`; FE polling nhẹ mỗi **15 giây** khi Chủ hộ (`OWNER`) online (hiển thị ngay cảnh báo chưa đọc khi đăng nhập lại, không tự động đánh dấu đã đọc chỉ vì đã tải danh sách, không reload bảng tồn kho vi phạm `K13`). Tích hợp vào `web/app/(workspace)/layout.tsx` vẫn cần phối hợp với chủ sở hữu shared FE; trong thời gian chờ hoặc khi triển khai độc lập, component hoạt động tại `/inventory`. Also note `D3-06`: lookup operation `GET /api/*/operations/{operationType}/{requestKey}` không tìm thấy trả HTTP `200` với `status: "NOT_FOUND"` (không xoay key khi `PROCESSING` hoặc `NOT_FOUND`).
- `[CẦN CHỐT - XN-FE-TEST]` **Công cụ test component FE (`F19`):** `web/package.json` hiện chưa cài test runner cho React component (`vitest`, `@testing-library/react`, `jsdom`). Pure TS logic tests chạy ngay bằng `node --experimental-strip-types --test` trên `.test.mts` dùng relative imports (loại khỏi `tsconfig.json` hoặc đặt trong `web/tests/`). Để chạy các **React component behavior tests** nêu dưới đây, đề xuất bổ sung `vitest` + `@testing-library/react` + `jsdom` (chỉ cài khi bạn phê duyệt triển khai).

---

## File Structure

- **Shared Client, Session & Guards (`web/lib/`, `web/types/`):**
  - Create: `web/types/product-inventory.ts` (types chính xác theo DTO BE: `ProductItem`, `CategoryItem`, `InventoryBalanceItem`, `StockVoucherPayload`, `StockLedgerEntry`, `OwnerAlertItem`, `ApiError`)
  - Create: `web/lib/submission-guard.ts` (pure TS không dùng `@/`: máy trạng thái `IDLE | SUBMITTING | REJECTED_EDITABLE | UNCERTAIN_LOCKED` cho `G3` / `F08`)
  - Create: `web/lib/api-client.ts` (wrapper `fetch` qua base URL cấu hình, `credentials: "include"`, xử lý `401` thử `POST /api/auth/refresh` tối đa 1 lần trước khi báo hết phiên, chuẩn hóa `ApiClientError`)
  - Create: `web/lib/auth-session.ts` (gọi `GET /api/auth/me`, cung cấp `useAuthSession()` trả `user`, `hasPermission(code)`, `isOwner`, `status`)
- **Product Feature (`web/features/products/`):**
  - Create: `web/features/products/api.ts` (calls `/api/products/**`, `/api/categories/**`)
  - Create: `web/features/products/validation.ts` (pure TS không dùng `@/`: 10 đơn vị cố định, kiểm tra giá nguyên VND dương, scale tồn đầu, helper map dữ liệu Excel 8 cột `P16`)
  - Create: `web/features/products/category-manager.tsx` (modal quản lý danh mục phẳng `FR-PROD05`)
  - Create: `web/features/products/product-form-modal.tsx` (form tạo/sửa sản phẩm + tồn đầu 2 bước + `submission-guard` + phục hồi `ZERO_BALANCE_INIT` & `POSITIVE_INITIAL_STOCK`)
  - Create: `web/features/products/product-tab.tsx` (danh sách, tìm/lọc, chi tiết, ngừng/mở bán, thử lại khởi tạo tồn đầu, xuất Excel `FR-PROD07–08`)
- **Inventory Core Feature (`web/features/inventory/`):**
  - Create: `web/features/inventory/api.ts` (calls `/api/inventory/**`)
  - Create: `web/features/inventory/voucher-helpers.ts` (pure TS không dùng `@/`: máy quét barcode `K14`, tính tồn dự kiến, map `lineErrors`, kiểm tra điều kiện hiển thị nút bù `F09`)
  - Create: `web/features/inventory/balance-tab.tsx` (danh sách tồn kho, trạng thái `balanceInitialized=false` không giả `0`, 4 trạng thái `K15–K17`, lọc dưới ngưỡng, thời điểm cập nhật + nút Làm mới, đặt/bỏ ngưỡng Chủ hộ)
  - Create: `web/features/inventory/voucher-drawer.tsx` (phiếu nhập/xuất nhiều dòng, quét mã `K14`, xác nhận trước khi gửi, cảnh báo rời trang `K02`, `UNCERTAIN_LOCKED` khi timeout, hiển thị `lineErrors`)
  - Create: `web/features/inventory/ledger-tab.tsx` (sổ kho S, ẩn nút bù khi `isInitialStock=true`, bộ lọc `FR-INV07`, chuẩn bị slot cho tab sổ R ở Plan 06 và phiếu nhận trả toàn hỏng ở Plan 07)
  - Create: `web/features/inventory/owner-alerts-bar.tsx` (hiển thị & xác nhận đã xem đủ 5 loại cảnh báo `K08`/`R15`/`R17`/`T11`/`T14` cho Chủ hộ; sẵn sàng gắn workspace scope)
  - Modify: `web/features/inventory/screen.tsx` (shell điều phối các tab theo quyền thực tế, bỏ hoàn toàn `useDemo()`)
  - Modify: `web/app/(workspace)/inventory/page.tsx` (dùng guard theo phiên thật `useAuthSession()` thay `Access` demo)
- **Tests (`web/tests/` — tách ngoài `app/`/`features/` để tránh xung đột `next build` với Node ESM `.mts`):**
  - Create: `web/tests/submission-guard.test.mts`
  - Create: `web/tests/product-validation.test.mts`
  - Create: `web/tests/voucher-helpers.test.mts`
  - Create (khi chốt `XN-FE-TEST`): `web/tests/components/inventory-phase1.test.tsx`

---

### Task 1: Shared Types, `submission-guard.ts` (`F08`), `api-client.ts` & Auth Session (`F15`)

**Files:**
- Create: `web/types/product-inventory.ts`
- Create: `web/lib/submission-guard.ts`
- Create: `web/lib/api-client.ts`
- Create: `web/lib/auth-session.ts`
- Test: `web/tests/submission-guard.test.mts`

**Interfaces:**
- Consumes: `GET /api/auth/me`, `POST /api/auth/refresh`, chuẩn `ApiErrorResponse` từ Plan 01 & Plan 02.
- Produces:
  - `SubmissionState`: `{ status: "IDLE" | "SUBMITTING" | "REJECTED_EDITABLE" | "UNCERTAIN_LOCKED" | "CONFLICT_LOCKED" | "RECOVERY_PAYLOAD_MISSING" | "SESSION_EXPIRED_UNCERTAIN" | "PERMISSION_REVOKED_UNCERTAIN" | "RESOLVED_SUCCEEDED", requestKey: string | null, frozenPayloadHash: string | null, frozenPayload: Record<string, unknown> | null, lastError: string | null }` với các pure transition `beginSubmit`, `onDefinitiveBusinessReject`, `onIdempotencyConflict`, `onUncertainOrTransientError`, `onSessionExpiredWhileUncertain`, `onPermissionRevokedWhileUncertain`, `onLookupResult(status: "SUCCEEDED" | "FAILED" | "PROCESSING" | "NOT_FOUND" | "FORBIDDEN_OR_OTHER_ACTOR")`, `restoreFromRecoveryRecord(record, currentSession)`, `verifyReenteredPayloadForMissingRecovery(state, reenteredPayload, hashFn)`, `onFormEdited`, `onSucceeded`.
  - `InflightRecoveryStore`: helper lưu/đọc/xóa `InflightRecoveryRecord` (`{ schemaVersion: 1, tenantId, userId, operationType, resourceScopeId, requestKey, payloadHash, canonicalPayload, summaryLabel, startedAt }`) trong `sessionStorage` theo khóa `ragpos:inflight-op:${tenantId}:${userId}:${operationType}:${resourceScopeId ?? "global"}` — chỉ ghi ngay trước khi `fetch()` (không lưu phiếu nháp), tự xác minh khớp `(tenantId, userId)` & `payloadHash`, tự lọc bỏ mọi trường nhạy cảm, và xóa ngay khi kết thúc hoặc đăng xuất (`V3-01`).
  - `apiRequest<T>(path: string, options?: ApiRequestOptions): Promise<T>` (tự gửi `credentials: "include"`, xử lý `401` refresh 1 lần rồi báo `SESSION_EXPIRED`, đọc 5 giá trị `rejectionClass` từ `ApiErrorResponse` thay vì đoán theo HTTP status code — `V3-02`).
  - `useAuthSession()` -> `{ status: "loading" | "ready" | "unauthenticated" | "error", user, hasPermission(code), isOwner, reload }`.

- [ ] **Step 1: Viết failing unit test `web/tests/submission-guard.test.mts` (đủ 8 kịch bản `V3-01` + 5 kịch bản FE của `V3-02`)**

```ts
import test from "node:test";
import assert from "node:assert/strict";
import {
  createInitialSubmissionState,
  canonicalHash,
  beginSubmit,
  onDefinitiveBusinessReject,
  onIdempotencyConflict,
  onUncertainOrTransientError,
  onSessionExpiredWhileUncertain,
  onPermissionRevokedWhileUncertain,
  onLookupResult,
  onFormEdited,
  restoreFromRecoveryRecord,
  verifyReenteredPayloadForMissingRecovery,
  saveRecoveryRecord,
  loadRecoveryRecord,
  clearRecoveryRecord,
} from "../lib/submission-guard.ts";

const makeStorage = () => {
  const m = new Map<string, string>();
  return {
    getItem: (k: string) => m.get(k) ?? null,
    setItem: (k: string, v: string) => void m.set(k, v),
    removeItem: (k: string) => void m.delete(k),
  };
};

// V3-01 #1 & #4: Reload when BE never received request -> lookup NOT_FOUND -> replay exact key & canonicalPayload
test("V3-01 #1/#4: reload with lookup NOT_FOUND stays UNCERTAIN_LOCKED and replays exact saved canonicalPayload", () => {
  const storage = makeStorage();
  const payload = { reasonCode: "RESTOCK", items: [{ productId: "p1", quantity: "5" }] };
  const hash = canonicalHash(payload);
  const s1 = beginSubmit(createInitialSubmissionState(), () => "key-1", payload, hash);
  saveRecoveryRecord(storage, {
    schemaVersion: 1, tenantId: "tA", userId: "u1", operationType: "STOCK_IN", resourceScopeId: null,
    requestKey: s1.requestKey!, payloadHash: hash, canonicalPayload: payload, summaryLabel: "Nhập 1 dòng", startedAt: "2026-12-14T09:00:00Z",
  });
  const loaded = loadRecoveryRecord(storage, { tenantId: "tA", userId: "u1", operationType: "STOCK_IN", resourceScopeId: null });
  assert.ok(loaded);
  const restored = restoreFromRecoveryRecord(loaded, { tenantId: "tA", userId: "u1" });
  const afterNotFound = onLookupResult(restored, "NOT_FOUND");
  assert.equal(afterNotFound.status, "UNCERTAIN_LOCKED");
  assert.equal(afterNotFound.requestKey, "key-1");
  assert.deepEqual(afterNotFound.frozenPayload, payload);

  // Replay reuses exact key-1 and exact canonicalPayload
  const replay = beginSubmit(afterNotFound, () => "key-2-forbidden", payload, hash);
  assert.equal(replay.requestKey, "key-1");
  assert.deepEqual(replay.frozenPayload, payload);
});

// V3-01 #2: Reload while original transaction is still uncommitted (PROCESSING)
test("V3-01 #2: reload with lookup PROCESSING keeps UNCERTAIN_LOCKED and ignores edits", () => {
  const payload = { reasonCode: "RESTOCK", items: [{ productId: "p1", quantity: "5" }] };
  const s = onUncertainOrTransientError(beginSubmit(createInitialSubmissionState(), () => "key-1", payload, canonicalHash(payload)), "Timeout");
  const afterProc = onLookupResult(s, "PROCESSING");
  assert.equal(afterProc.status, "UNCERTAIN_LOCKED");
  assert.equal(onFormEdited(afterProc).status, "UNCERTAIN_LOCKED");
  assert.equal(afterProc.requestKey, "key-1");
});

// V3-01 #3: Reload when BE committed but response was lost -> lookup SUCCEEDED clears recovery record
test("V3-01 #3: reload with lookup SUCCEEDED marks RESOLVED_SUCCEEDED and clears storage", () => {
  const storage = makeStorage();
  const payload = { reasonCode: "RESTOCK", items: [{ productId: "p1", quantity: "5" }] };
  const rec = {
    schemaVersion: 1 as const, tenantId: "tA", userId: "u1", operationType: "STOCK_IN" as const, resourceScopeId: null,
    requestKey: "key-1", payloadHash: canonicalHash(payload), canonicalPayload: payload, summaryLabel: "Nhập 1 dòng", startedAt: "2026-12-14T09:00:00Z",
  };
  saveRecoveryRecord(storage, rec);
  const restored = restoreFromRecoveryRecord(rec, { tenantId: "tA", userId: "u1" });
  const done = onLookupResult(restored, "SUCCEEDED");
  assert.equal(done.status, "RESOLVED_SUCCEEDED");
  clearRecoveryRecord(storage, { tenantId: "tA", userId: "u1", operationType: "STOCK_IN", resourceScopeId: null });
  assert.equal(loadRecoveryRecord(storage, { tenantId: "tA", userId: "u1", operationType: "STOCK_IN", resourceScopeId: null }), null);
});

// V3-01 #5: Recovery payload differs from original hash -> refused
test("V3-01 #5: rejects replay if payload differs from frozen hash or corrupted recovery payload", () => {
  const payloadA = { reasonCode: "RESTOCK", items: [{ productId: "p1", quantity: "5" }] };
  const payloadB = { reasonCode: "RESTOCK", items: [{ productId: "p1", quantity: "6" }] };
  const s = onUncertainOrTransientError(beginSubmit(createInitialSubmissionState(), () => "key-1", payloadA, canonicalHash(payloadA)), "Timeout");
  assert.throws(() => beginSubmit(s, () => "key-2", payloadB, canonicalHash(payloadB)), /PAYLOAD_HASH_MISMATCH/);

  const missingState = { ...s, status: "RECOVERY_PAYLOAD_MISSING" as const, frozenPayload: null };
  assert.throws(() => verifyReenteredPayloadForMissingRecovery(missingState, payloadB, canonicalHash), /PAYLOAD_HASH_MISMATCH/);
  const verified = verifyReenteredPayloadForMissingRecovery(missingState, payloadA, canonicalHash);
  assert.equal(verified.status, "UNCERTAIN_LOCKED");
  assert.deepEqual(verified.frozenPayload, payloadA);
});

// V3-01 #6 & #7: Re-login same actor/tenant restores; different actor or tenant cannot access recovery record
test("V3-01 #6/#7: re-login matching actor+tenant restores key; different actor or tenant is denied", () => {
  const storage = makeStorage();
  const payload = { reasonCode: "RESTOCK", items: [{ productId: "p1", quantity: "5" }] };
  const rec = {
    schemaVersion: 1 as const, tenantId: "tA", userId: "u1", operationType: "STOCK_IN" as const, resourceScopeId: null,
    requestKey: "key-1", payloadHash: canonicalHash(payload), canonicalPayload: payload, summaryLabel: "Nhập", startedAt: "2026-12-14T09:00:00Z",
  };
  saveRecoveryRecord(storage, rec);

  const sExpired = onSessionExpiredWhileUncertain(onUncertainOrTransientError(
    beginSubmit(createInitialSubmissionState(), () => "key-1", payload, canonicalHash(payload)), "401",
  ));
  assert.equal(sExpired.status, "SESSION_EXPIRED_UNCERTAIN");
  assert.equal(sExpired.requestKey, "key-1");

  // Same actor + tenant after re-login -> restored
  const restored = restoreFromRecoveryRecord(rec, { tenantId: "tA", userId: "u1" });
  assert.equal(restored.requestKey, "key-1");
  assert.equal(restored.status, "UNCERTAIN_LOCKED");

  // Different actor or different tenant -> inaccessible
  assert.equal(loadRecoveryRecord(storage, { tenantId: "tA", userId: "u2", operationType: "STOCK_IN", resourceScopeId: null }), null);
  assert.equal(loadRecoveryRecord(storage, { tenantId: "tB", userId: "u1", operationType: "STOCK_IN", resourceScopeId: null }), null);
  assert.throws(() => restoreFromRecoveryRecord(rec, { tenantId: "tA", userId: "u2" }));
  assert.throws(() => restoreFromRecoveryRecord(rec, { tenantId: "tB", userId: "u1" }));
});

// V3-01 #8 & V3-02 #1/#2/#3/#4/#5: IDEMPOTENCY_CONFLICT never unlocks or rotates key automatically
test("V3-02 #1-#5: IDEMPOTENCY_CONFLICT enters CONFLICT_LOCKED without rotating key and resolves only via lookup", () => {
  const payloadA = { reasonCode: "RESTOCK", items: [{ productId: "p1", quantity: "5" }] };
  const s1 = beginSubmit(createInitialSubmissionState(), () => "key-1", payloadA, canonicalHash(payloadA));
  const sConflict = onIdempotencyConflict(s1, "Nội dung gửi lại không khớp thao tác gốc");
  assert.equal(sConflict.status, "CONFLICT_LOCKED");
  assert.equal(sConflict.requestKey, "key-1");
  // Editing or attempting to rotate to key-2 MUST be blocked while CONFLICT_LOCKED
  assert.equal(onFormEdited(sConflict).status, "CONFLICT_LOCKED");
  assert.throws(() => beginSubmit(sConflict, () => "key-2", payloadA, canonicalHash(payloadA)));

  // Case A: Original op actually SUCCEEDED -> resolves without duplicate
  assert.equal(onLookupResult(sConflict, "SUCCEEDED").status, "RESOLVED_SUCCEEDED");
  // Case B: Original op still PROCESSING -> stays locked
  assert.equal(onLookupResult(sConflict, "PROCESSING").status, "UNCERTAIN_LOCKED");
  // Case C: Original op belonged to another actor/tenant -> lookup forbidden -> stays CONFLICT_LOCKED
  assert.equal(onLookupResult(sConflict, "FORBIDDEN_OR_OTHER_ACTOR").status, "CONFLICT_LOCKED");
  // Case D: Original op durably FAILED -> ONLY now safe to unlock and rotate to key-2
  const sFailed = onLookupResult(sConflict, "FAILED", "Dòng Y đang kiểm kê");
  assert.equal(sFailed.status, "REJECTED_EDITABLE");
  const sNew = beginSubmit(onFormEdited(sFailed), () => "key-2", { ...payloadA, note: "fixed" }, canonicalHash({ ...payloadA, note: "fixed" }));
  assert.equal(sNew.requestKey, "key-2");
});

// Revoked permission during recovery + definitive business rejection unlock
test("V3-01/V3-02: permission revocation locks safely; only DEFINITIVE_BUSINESS_REJECTION unlocks directly", () => {
  const payload = { reasonCode: "RESTOCK", items: [{ productId: "p1", quantity: "5" }] };
  const s1 = beginSubmit(createInitialSubmissionState(), () => "key-1", payload, canonicalHash(payload));
  const sRevoked = onPermissionRevokedWhileUncertain(onUncertainOrTransientError(s1, "Timeout"), "Quyền đã bị thu hồi");
  assert.equal(sRevoked.status, "PERMISSION_REVOKED_UNCERTAIN");
  assert.equal(sRevoked.requestKey, "key-1");

  const sDefReject = onDefinitiveBusinessReject(s1, "Thiếu tồn khả dụng");
  assert.equal(sDefReject.status, "REJECTED_EDITABLE");
  const sNew = beginSubmit(onFormEdited(sDefReject), () => "key-2", { ...payload, note: "retry" }, canonicalHash({ ...payload, note: "retry" }));
  assert.equal(sNew.requestKey, "key-2");
});
```

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `node --experimental-strip-types --test web/tests/submission-guard.test.mts`
Expected: FAIL trước khi implement (`Cannot find module` ở bước tạo file, và sau khi tạo khung hàm stub rỗng phải xác nhận assertion FAIL vì hành vi nghiệp vụ chưa đúng trước khi viết logic thật — `V3-08`).

- [ ] **Step 3: Implement `product-inventory.ts`, `submission-guard.ts`, `api-client.ts`, `auth-session.ts`**
  - Lưu ý `tsconfig.json`: bổ sung `"exclude": ["node_modules", "tests"]` khi triển khai để import `.ts` trong `web/tests/*.test.mts` không xung đột với `next build`.
  - Xử lý phiên trong `api-client.ts`: khi nhận `401` (không phải trên chính `/api/auth/refresh`), gọi `POST /api/auth/refresh` 1 lần (`credentials: "include"`); nếu refresh thành công thì lặp lại request đọc (hoặc nhắc người dùng bấm "Thử lại đúng lệnh cũ" với lệnh ghi đang `UNCERTAIN_LOCKED`); nếu refresh cũng `401` thì chuyển về `SESSION_EXPIRED_UNCERTAIN` (giữ nguyên `InflightRecoveryRecord`) và hướng dẫn đăng nhập lại.
  - Chuẩn hóa payload & lọc trường nhạy cảm: `saveRecoveryRecord` chỉ nhận danh sách trường nghiệp vụ được khai báo sẵn (whitelist theo từng `operationType`), không bao giờ lưu `Authorization`, `Cookie`, `password`, `pin` hay thông tin khách hàng.

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `node --experimental-strip-types --test web/tests/submission-guard.test.mts`
Expected: PASS (7/7 test blocks phủ đủ 8 kịch bản `V3-01` và 5 kịch bản FE `V3-02`).

- [ ] **Step 5: Commit** (`feat(web): add submission guard state machine, API client, and auth session hook`)

---

### Task 2: Pure Validation & Excel Mapping cho Product (`P01–P16`, `FR-PROD08`)

**Files:**
- Create: `web/features/products/validation.ts`
- Create: `web/features/products/api.ts`
- Test: `web/tests/product-validation.test.mts`

**Interfaces:**
- Consumes: `apiRequest`, `web/types/product-inventory.ts`.
- Produces:
  - `FIXED_UNITS`: mảng 10 đơn vị cố định (`cai`, `chai`, `lon`, `hop`, `goi`, `tui`, `thung`, `bo` scale `0`; `kg`, `lit` scale `3`) kèm nhãn và ví dụ số lẻ.
  - `validateProductForm(input, options: { mode: "create" | "edit", canStockIn: boolean })` -> `Record<string, string>`.
  - `buildProductExportRows(items: ProductExportRow[])` -> `(string | number)[][]` (đúng 8 cột Product `P16`, không có cột kho).

- [ ] **Step 1: Viết failing test `web/tests/product-validation.test.mts`**

```ts
import test from "node:test";
import assert from "node:assert/strict";
import { validateProductForm, buildProductExportRows } from "../features/products/validation.ts";

test("rejects non-positive/fractional VND price and wrong initial quantity scale", () => {
  const err1 = validateProductForm(
    { name: "Sữa", unitCode: "chai", sellingPrice: "0", initialQuantity: "1.25", sku: "", barcode: "" },
    { mode: "create", canStockIn: true },
  );
  assert.ok(err1.sellingPrice);
  assert.ok(err1.initialQuantity);

  const err2 = validateProductForm(
    { name: "Gạo", unitCode: "kg", sellingPrice: "12.5", initialQuantity: "1.2345", sku: "", barcode: "" },
    { mode: "create", canStockIn: true },
  );
  assert.ok(err2.sellingPrice);
  assert.ok(err2.initialQuantity);

  const ok = validateProductForm(
    { name: "Gạo", unitCode: "kg", sellingPrice: "25000", initialQuantity: "1.25", sku: "", barcode: "0012" },
    { mode: "create", canStockIn: true },
  );
  assert.deepEqual(ok, {});
});

test("builds 8 Product-only Excel columns preserving leading zeros and formula-like text as strings", () => {
  const rows = buildProductExportRows([
    {
      sku: "0012",
      barcode: "=SUM(A1)",
      productName: "Nước suối",
      categoryName: null,
      unitCode: "chai",
      sellingPrice: 10000,
      currency: "VND",
      status: "ACTIVE",
    },
  ]);
  assert.equal(rows[0].length, 8);
  assert.deepEqual(rows[0], ["Mã SKU", "Barcode", "Tên sản phẩm", "Danh mục", "Đơn vị", "Giá bán", "Tiền tệ", "Trạng thái"]);
  assert.equal(typeof rows[1][0], "string");
  assert.equal(rows[1][0], "0012");
  assert.equal(typeof rows[1][1], "string");
  assert.equal(rows[1][1], "=SUM(A1)");
  assert.equal(rows[1][5], 10000);
});
```

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `node --experimental-strip-types --test web/tests/product-validation.test.mts`
Expected: FAIL (`Cannot find module`).

- [ ] **Step 3: Implement `validation.ts` và `api.ts`**

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `node --experimental-strip-types --test web/tests/product-validation.test.mts`
Expected: PASS (2/2 tests).

- [ ] **Step 5: Commit** (`feat(web): add product validation, API client, and P16 Excel export mapper`)

---

### Task 3: UI Quản lý Danh mục (`FR-PROD05`) & Form Sản phẩm + Tồn đầu hai bước (`FR-PROD01–06`)

**Files:**
- Create: `web/features/products/category-manager.tsx`
- Create: `web/features/products/product-form-modal.tsx`

**Interfaces:**
- Consumes: `web/features/products/api.ts`, `validation.ts`, `submission-guard.ts`, `web/components/ui.tsx`.
- Produces:
  - `<CategoryManagerModal open onClose onChanged />` (tạo, đổi tên, ngừng/kích hoạt lại danh mục phẳng `FR-PROD05`, không có nút xóa).
  - `<ProductFormModal mode="create" | "edit" product canStockIn onClose onSaved />`.

- [ ] **Step 1: Xác định test hành vi component bắt buộc (`XN-FE-TEST`) & Implement `category-manager.tsx`, `product-form-modal.tsx`**
  - Hành vi bắt buộc trong `product-form-modal.tsx`:
    - Ẩn hoàn toàn trường "Tồn kho ban đầu" khi `mode === "edit"` hoặc `!canStockIn` (Quản lý không có `inventory.stock_in` chỉ tạo với tồn `0`).
    - Khi tạo thành công bước Product nhưng `initialStockStatus` thuộc `RETRY_REQUIRED`, `PENDING` hoặc **`FAILED`** (`V2-02`): hiển thị rõ `productId`, `sku`, trạng thái chưa hoàn tất (kèm `lastError` nếu `FAILED`), và nút **"Thử lại"** / **"Thử lại sau khi khắc phục"** đúng quyền thống nhất (`product.manage` cho `ZERO_BALANCE_INIT` — đề xuất `XN-AUTH-06`; `inventory.stock_in` cho `POSITIVE_INITIAL_STOCK`). Không tạo lại hay tự xóa sản phẩm.
    - Dùng `SubmissionState` + `InflightRecoveryStore` (`V2-01`, `V3-01`, `V3-02`): ngay trước khi gửi `POST /api/products` (hoặc `PUT /api/products/{id}` / category write), lưu `InflightRecoveryRecord` tối giản vào `sessionStorage` theo `(tenantId, userId, CREATE_PRODUCT|UPDATE_PRODUCT|CREATE_CATEGORY|UPDATE_CATEGORY)`. Khi timeout khóa các input (`UNCERTAIN_LOCKED`), hiện nút **"Kiểm tra kết quả"** (`GET /api/products/operations/{operationType}/{key}`) và **"Thử lại đúng lệnh cũ"** (kể cả sau reload trang vẫn replay đúng `(requestKey, canonicalPayload)` đã khớp `payloadHash` dù lookup trả `NOT_FOUND`). Khi nhận `rejectionClass === "IDEMPOTENCY_CONFLICT"` chuyển `CONFLICT_LOCKED` không xoay khóa và tự tra cứu trạng thái gốc.
    - Khi sửa nhận `409 VERSION_CONFLICT` (`DEFINITIVE_BUSINESS_REJECTION`): hiện thông báo yêu cầu tải lại bản mới nhất, không tự ghi đè.
  - Component test cases (chạy khi chốt `XN-FE-TEST`):
    - *Case 3A:* Render `ProductFormModal` với `mode="create", canStockIn=false` → ô `initialQuantity` không xuất hiện trong DOM; submit gọi `POST /api/products` không gửi tồn dương.
    - *Case 3B (`V2-01`, `V3-01`, `V3-02`):* Mock `POST /api/products` reject `TypeError("Failed to fetch")` → input `disabled`, lưu `InflightRecoveryRecord`; giả lập reload → lookup trả `NOT_FOUND` vẫn giữ `disabled` và bấm "Thử lại đúng lệnh cũ" gửi lại đúng `Idempotency-Key` và `canonicalPayload` ban đầu; mock trả `409 IDEMPOTENCY_CONFLICT` → giữ `CONFLICT_LOCKED`, không sinh khóa mới và gọi lookup trạng thái gốc.
    - *Case 3C (`V2-02`):* Render kết quả tạo sản phẩm với `initialStockStatus = "FAILED"` → hiển thị lỗi và nút "Thử lại sau khi khắc phục" gọi `POST /api/products/{id}/initial-stock/retry`.

- [ ] **Step 2: Kiểm tra lint**

Run: `npm --prefix web run lint`
Expected: 0 errors.

- [ ] **Step 3: Commit** (`feat(web): implement category manager and recoverable product form modal`)

---

### Task 4: Tab Sản phẩm, Chi tiết, Ngừng/Mở bán & Xuất Excel (`FR-PROD04`, `FR-PROD07–08`)

**Files:**
- Create: `web/features/products/product-tab.tsx`

**Interfaces:**
- Consumes: `product-form-modal.tsx`, `category-manager.tsx`, `web/lib/format.ts` (`downloadExcel`, `formatMoney`).
- Produces: `<ProductTab canManage canExport canStockIn />`.

- [ ] **Step 1: Implement `product-tab.tsx`**
  - Tìm kiếm theo tên/SKU/barcode, lọc danh mục & trạng thái (`ACTIVE` / `DISCONTINUED`), phân trang server-side; trạng thái loading/empty/error + thử lại độc lập.
  - Nút "Xuất Excel" chỉ hiện khi `canExport`, disabled khi kết quả lọc rỗng hoặc đang xuất; gọi `GET /api/products/export` (toàn bộ kết quả lọc qua mọi trang) → `buildProductExportRows` → `downloadExcel`; lỗi cho thử lại và không báo thành công (`FR-PROD08`).
  - Ở cả **danh sách** lẫn **drawer chi tiết**: nếu `initialStockStatus` thuộc `"RETRY_REQUIRED"`, `"PENDING"` hoặc **`"FAILED"`** (`V2-02`) → hiện badge trạng thái chưa hoàn tất (hiển thị nguyên nhân lỗi với `"FAILED"`) và nút **"Thử lại"** đúng quyền thống nhất (`product.manage` cho `ZERO_BALANCE_INIT` — chờ chốt `XN-AUTH-06`; `inventory.stock_in` cho `POSITIVE_INITIAL_STOCK`); gỡ badge ngay khi retry trả `SUCCEEDED` (`F01`, `F02`, `P13–P14`).

- [ ] **Step 2: Kiểm tra lint**

Run: `npm --prefix web run lint`
Expected: 0 errors.

- [ ] **Step 3: Commit** (`feat(web): implement product catalog tab with P16 Excel export and initial stock retry`)

---

### Task 5: Pure Helpers cho Phiếu Nhập/Xuất, Máy quét Barcode (`K14`) & Điều kiện Bù (`F09`)

**Files:**
- Create: `web/features/inventory/api.ts`
- Create: `web/features/inventory/voucher-helpers.ts`
- Test: `web/tests/voucher-helpers.test.mts`

**Interfaces:**
- Produces:
  - `applyScannedProductToLines(lines, scannedProduct)` -> `{ lines, focusProductId, action: "incremented" | "added_integer" | "focused_decimal" }` (đúng `K14`).
  - `computeProjectedOnHand(direction: "IN" | "OUT", currentOnHand: number, qty: number)` -> `number`.
  - `canShowCompensateAction(entry: { movementType: string; isInitialStock: boolean; compensatesTransactionId: string | null; alreadyCompensated: boolean }, isOwner: boolean)` -> `boolean` (trả `false` khi `!isOwner`, `isInitialStock === true`, `compensatesTransactionId != null`, hoặc `movementType` không thuộc `STOCK_IN`/`STOCK_OUT` — `F09`).

- [ ] **Step 1: Viết failing unit test `web/tests/voucher-helpers.test.mts`**

```ts
import test from "node:test";
import assert from "node:assert/strict";
import { applyScannedProductToLines, canShowCompensateAction } from "../features/inventory/voucher-helpers.ts";

test("scanner increments integer units and focuses decimal units without overwriting typed quantity", () => {
  const chai = { productId: "p-chai", sku: "SP1", name: "Nước", unitCode: "chai", quantityScale: 0, availableQuantity: 10 };
  const kg = { productId: "p-kg", sku: "SP2", name: "Gạo", unitCode: "kg", quantityScale: 3, availableQuantity: 20 };

  const r1 = applyScannedProductToLines([], chai);
  assert.equal(r1.lines.length, 1);
  assert.equal(r1.lines[0].quantity, "1");

  const r2 = applyScannedProductToLines(r1.lines, chai);
  assert.equal(r2.lines.length, 1);
  assert.equal(r2.lines[0].quantity, "2");

  const r3 = applyScannedProductToLines(r2.lines, kg);
  assert.equal(r3.lines.length, 2);
  assert.equal(r3.lines[1].quantity, "");
  assert.equal(r3.focusProductId, "p-kg");

  const edited = r3.lines.map((l) => (l.productId === "p-kg" ? { ...l, quantity: "1.25" } : l));
  const r4 = applyScannedProductToLines(edited, kg);
  assert.equal(r4.lines.length, 2);
  assert.equal(r4.lines[1].quantity, "1.25");
  assert.equal(r4.focusProductId, "p-kg");
});

test("hides compensate button for initial stock, non-manual movements, and non-owners", () => {
  assert.equal(canShowCompensateAction({ movementType: "STOCK_IN", isInitialStock: true, compensatesTransactionId: null, alreadyCompensated: false }, true), false);
  assert.equal(canShowCompensateAction({ movementType: "RETURN_IN", isInitialStock: false, compensatesTransactionId: null, alreadyCompensated: false }, true), false);
  assert.equal(canShowCompensateAction({ movementType: "STOCK_IN", isInitialStock: false, compensatesTransactionId: null, alreadyCompensated: false }, false), false);
  assert.equal(canShowCompensateAction({ movementType: "STOCK_IN", isInitialStock: false, compensatesTransactionId: null, alreadyCompensated: false }, true), true);
});
```

- [ ] **Step 2: Chạy test xác nhận FAIL**

Run: `node --experimental-strip-types --test web/tests/voucher-helpers.test.mts`
Expected: FAIL (`Cannot find module`).

- [ ] **Step 3: Implement `api.ts` và `voucher-helpers.ts`**

- [ ] **Step 4: Chạy test xác nhận PASS**

Run: `node --experimental-strip-types --test web/tests/voucher-helpers.test.mts`
Expected: PASS (2/2 tests).

- [ ] **Step 5: Commit** (`feat(web): add inventory API client, K14 scanner helper, and F09 compensation guard`)

---

### Task 6: Tab Tồn kho, Ngưỡng (`FR-INV01`, `FR-INV06`), Phiếu Nhập/Xuất (`FR-INV02–03`) & Cảnh báo Chủ hộ (`K08`, `F06`, `F07`)

**Files:**
- Create: `web/features/inventory/balance-tab.tsx`
- Create: `web/features/inventory/voucher-drawer.tsx`
- Create: `web/features/inventory/owner-alerts-bar.tsx`

**Interfaces:**
- Consumes: `web/features/inventory/api.ts`, `voucher-helpers.ts`, `submission-guard.ts`, `web/components/ui.tsx`.
- Produces:
  - `<BalanceTab canStockIn canStockOut canManageThreshold isOwner onOpenLedgerForProduct />`
  - `<VoucherDrawer direction="IN" | "OUT" open onClose onSubmitted />`
  - `<OwnerAlertsBar />` (tự kiểm tra `isOwner`, hỗ trợ đủ 5 `alertType`: `DAMAGE_LOSS_STOCK_OUT`, `RECONCILIATION_OVERDUE`, `LATE_PAYMENT_AFTER_RELEASE`, `RETURN_DAMAGED`, `RETURN_DISCREPANCY`; thiết kế gọn để tái sử dụng ở phạm vi workspace khi `XN-FE-ALERTS` được duyệt).

- [ ] **Step 1: Implement `balance-tab.tsx`, `voucher-drawer.tsx`, `owner-alerts-bar.tsx`**
  - `balance-tab.tsx`:
    - KPI đếm số mã hàng, số mã dưới ngưỡng, số mã hết hàng/đã giữ hết (không cộng khác đơn vị).
    - Nếu `balanceInitialized === false`: hiển thị nhãn "Chưa đồng bộ số dư kho" (không hiển thị `0` giả — `F01`).
    - Hiện thời điểm cập nhật gần nhất + nút "Làm mới" (`K13`), không tự reload bảng tồn kho.
    - Quét barcode chế độ tra cứu không sửa số lượng (`K14`); lọc dưới ngưỡng và lọc hàng ngừng bán `S = 0`; drawer đặt/bỏ ngưỡng cho Chủ hộ dùng `SubmissionState` + `InflightRecoveryStore` với `operationType = UPDATE_THRESHOLD` (`V3-01`, `V3-03`).
  - `voucher-drawer.tsx`:
    - Không lưu nháp server hay lưu local khi đang nhập (`K02`); gắn `beforeunload` và xác nhận khi đóng drawer đang có dữ liệu.
    - Quét mã dùng `applyScannedProductToLines` + tự `ref.focus()` ô số lượng cho `kg`/`lít`.
    - Dùng `SubmissionState` + `InflightRecoveryStore` (`V2-01`, `V3-01`, `V3-02`): chỉ lưu `InflightRecoveryRecord` (chỉ chứa `reasonCode`, `reasonDetail`, `sourceNote`, `note`, `items[{productId, quantity}]`) ngay trước khi bấm Gửi; khi timeout chuyển `UNCERTAIN_LOCKED` khóa sửa form; sau reload tự đọc bản ghi theo `(tenantId, userId, STOCK_IN|STOCK_OUT)` và gọi `GET /api/inventory/operations/{STOCK_IN|STOCK_OUT}/{key}` — nếu `NOT_FOUND`/`PROCESSING` vẫn giữ khóa sửa và cho bấm **"Thử lại đúng lệnh cũ"** gửi lại đúng `(requestKey, canonicalPayload)` đã khớp `payloadHash`; nếu nhận `rejectionClass === "IDEMPOTENCY_CONFLICT"` chuyển `CONFLICT_LOCKED` (không xoay khóa) và tra cứu trạng thái gốc; nếu nhận `401` hoặc bị thu hồi quyền `403` giữ nguyên `InflightRecoveryRecord`, không tự đổi khóa.
    - Khi lỗi có `rejectionClass === "DEFINITIVE_BUSINESS_REJECTION"` kèm `lineErrors`: xóa `InflightRecoveryRecord`, giữ nguyên form trong memory, chuyển `REJECTED_EDITABLE`, highlight dòng lỗi kèm `availableQuantity` mới nhất để sửa/bỏ dòng rồi gửi lại với khóa mới (`K02`, `K09`).
  - `owner-alerts-bar.tsx`:
    - Độc lập với nút "Làm mới" của bảng tồn kho (`K08`, `K13`); hiển thị ngay các cảnh báo chưa xác nhận (gồm cảnh báo phát sinh lúc Chủ hộ ngoại tuyến sau khi đăng nhập lại) và nút "Đã xem" (`POST /api/inventory/alerts/{id}/acknowledge`).
  - Component test cases (chạy khi chốt `XN-FE-TEST`):
    - *Case 6A:* Nhập phiếu có dòng X và Y, mock `POST /api/inventory/vouchers/stock-out` trả `409` (`rejectionClass="DEFINITIVE_BUSINESS_REJECTION"`) với `lineErrors=[{productId:Y, availableQuantity:4}]` → form giữ nguyên dữ liệu, dòng Y hiển thị lỗi "Khả dụng còn 4", không đóng drawer, cho phép sửa và gửi lại với `Idempotency-Key` mới.
    - *Case 6B (`V2-01`, `V3-01`, `V3-02`):* Mock `POST /api/inventory/vouchers/stock-in` reject timeout (request chưa tới BE) → lưu `InflightRecoveryRecord`, form chuyển `UNCERTAIN_LOCKED`; giả lập reload → bấm "Kiểm tra kết quả" nhận `NOT_FOUND` → input vẫn `disabled`, bấm "Thử lại đúng lệnh cũ" gửi lại chính `Idempotency-Key` & `canonicalPayload` ban đầu thành công và xóa `sessionStorage`; mock `409 IDEMPOTENCY_CONFLICT` → chuyển `CONFLICT_LOCKED` không xoay khóa; mock `401` khi đang phục hồi → hiện thông báo đăng nhập lại mà không xoay khóa.

- [ ] **Step 2: Kiểm tra lint**

Run: `npm --prefix web run lint`
Expected: 0 errors.

- [ ] **Step 3: Commit** (`feat(web): implement inventory balance tab, multi-line voucher drawer, and owner alerts bar`)

---

### Task 7: Tab Lịch sử Sổ kho S (`FR-INV07`, `K10–K11`), Nối `/inventory` & Kiểm tra Phân quyền theo Vai trò (`F15`, `F16`)

**Files:**
- Create: `web/features/inventory/ledger-tab.tsx`
- Modify: `web/features/inventory/screen.tsx`
- Modify: `web/app/(workspace)/inventory/page.tsx`

**Interfaces:**
- Consumes: `useAuthSession`, `ProductTab`, `BalanceTab`, `LedgerTab`, `OwnerAlertsBar`.
- Produces: Trang `/inventory` hoàn chỉnh GĐ 1 dùng 100% API thật, phân tab theo quyền thực tế từ Auth (`Sản phẩm` khi có `product.read`; `Tồn kho` khi có `inventory.read`; `Lịch sử kho` khi có `inventory.history.read`).

- [ ] **Step 1: Implement `ledger-tab.tsx` và cập nhật `screen.tsx`, `page.tsx`**
  - `ledger-tab.tsx`:
    - Bộ lọc khoảng ngày (kiểm tra `from <= to`), sản phẩm, loại giao dịch, người thực hiện, mã phiếu, mã đơn.
    - Nút "Bù sai sót" dùng `canShowCompensateAction` (chỉ `OWNER` trên `STOCK_IN`/`STOCK_OUT` thủ công gốc, **ẩn** khi `isInitialStock === true` — `F09`); modal bù hiển thị tồn dự kiến và dùng `SubmissionState` + `InflightRecoveryStore` với `operationType = COMPENSATE_STOCK` (`V3-01`, `V3-03`).
    - Chuẩn bị cấu trúc tab con trong Lịch sử kho để Plan 06 gắn "Lịch sử giữ hàng" và Plan 07 gắn "Phiếu nhận trả (gồm hỏng 100%)" (`F11`).
  - `screen.tsx` & `page.tsx`:
    - Bỏ hoàn toàn `useDemo()`; dùng `useAuthSession()`.
    - Phân tách rõ 4 trạng thái phiên: `loading` (skeleton), `unauthenticated` (hướng dẫn đăng nhập), `error` (lỗi xác minh phiên + thử lại), `ready` (chỉ render tab đúng quyền; không có cả `product.read` lẫn `inventory.read` thì hiện màn hình từ chối truy cập `403` cho `SALES_STAFF`/`SYSTEM_ADMIN`).
    - **Kiểm tra tách dữ liệu nền (`§8`):** khi user là `MANAGER` chỉ có `product.*`, `BalanceTab` và `LedgerTab` không mount và không có request nào gửi tới `/api/inventory/**`.
  - Component test cases & acceptance cho `F15`/`F16` (chạy khi chốt `XN-FE-TEST` + kiểm tra tích hợp khi `XN-FE-SHELL` hoàn tất):
    - *Case 7A (`MANAGER` chỉ có `product.*`):* Mở `/inventory` → chỉ hiện tab `Sản phẩm`, spy `fetch` xác nhận 0 request tới `/api/inventory/**`.
    - *Case 7B (`WAREHOUSE_STAFF` chỉ có `inventory.*`):* Mở `/inventory` → chỉ hiện `Tồn kho` và `Lịch sử kho`, không có nút thêm/sửa/xuất Product, không hiện nút "Bù sai sót" hay đặt ngưỡng.
    - *Case 7C (`SALES_STAFF` / `SYSTEM_ADMIN`):* Truy cập trực tiếp `/inventory` → hiển thị màn hình không có quyền truy cập, 0 request dữ liệu Product/Inventory.
    - *Case 7D (phối hợp `AppShell` `XN-FE-SHELL`):* Menu bên trái hiển thị mục "Kho" theo quyền thật (`product.read || inventory.read`), không phụ thuộc `DemoProvider`.

- [ ] **Step 2: Chạy toàn bộ checks FE hiện có**

Run: `node --experimental-strip-types --test web/tests/*.test.mts && npm --prefix web run lint && npm --prefix web run build`
Expected: Tất cả pure unit tests PASS, `eslint` 0 errors, `next build` thành công. (Sau khi chốt `XN-FE-TEST`, chạy thêm `npm --prefix web run test:components` cho các component test cases 3A–7C.)

- [ ] **Step 3: Commit** (`feat(web): wire real Product/Inventory tabs into /inventory and add role-isolated ledger`)

---

## Acceptance Criteria & Verification

- [ ] Quản lý chỉ có `product.*` không phát sinh request `/api/inventory/**`, vẫn phục hồi được khởi tạo tồn `0` (`F01`) mà không có quyền `inventory.stock_in`.
- [ ] Lỗi timeout khóa sửa form (`UNCERTAIN_LOCKED`) và buộc kiểm tra/thử lại đúng khóa cũ trước khi mở sửa (`F08`).
- [ ] Không hiển thị số `0` giả khi `balanceInitialized === false` hoặc khi lỗi nguồn kho (`F01`).
- [ ] Xuất Excel `FR-PROD08` đúng 8 cột Product qua tất cả trang lọc, giữ số `0` đầu và chống công thức.
- [ ] Phiếu nhập/xuất nhiều dòng xử lý máy quét barcode đúng `K14`, cảnh báo rời form, giữ form khi lỗi, tô rõ `lineErrors`.
- [ ] Sổ kho S ẩn nút bù với `isInitialStock === true` (`F09`); cảnh báo Chủ hộ hỗ trợ đủ 5 loại (`F06`, `F07`).
- [ ] Lệnh xác minh `node --experimental-strip-types --test web/tests/*.test.mts`, `npm --prefix web run lint`, `npm --prefix web run build` đều PASS (và component test suite PASS sau khi chốt `XN-FE-TEST`).
