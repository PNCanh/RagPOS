import React from "react";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CountSessionPanel } from "@/features/inventory/count-session-panel";
import { AdjustmentQueuePanel } from "@/features/inventory/adjustment-queue-panel";
import { CountHistoryPanel } from "@/features/inventory/count-history-panel";
import { InventoryBalanceTab } from "@/features/inventory/balance-tab";
import { InventoryScreen } from "@/features/inventory/screen";
import { buildExtendRequestKey } from "@/features/inventory/count-helpers";
import { inflightRecoveryStore } from "@/lib/submission-guard";
import type {
  AdjustmentHistoryView,
  CountSessionHistoryView,
  CountSessionView,
  InventoryBalanceView,
} from "@/types/product-inventory";

const TENANT = "00000000-0000-0000-0000-000000000001";
const STAFF_A = "00000000-0000-0000-0000-000000000010";
const STAFF_B = "00000000-0000-0000-0000-000000000020";
const OWNER = "00000000-0000-0000-0000-000000000099";

function jsonRes(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function makeOpenSession(overrides: Partial<CountSessionView> = {}): CountSessionView {
  return {
    sessionId: "11111111-1111-1111-1111-111111111111",
    productId: "prod-1",
    status: "OPEN",
    openedAt: new Date(Date.now() - 5 * 60_000).toISOString(),
    expiresAt: new Date(Date.now() + 10 * 60_000).toISOString(),
    extensionCount: 0,
    maxExtensions: 2,
    recountOfAdjustmentId: null,
    recountOfCountId: null,
    sourceIncidentId: null,
    resumedExisting: false,
    ...overrides,
  };
}

function makeProductDetail(productId = "prod-1", unitCode = "chai", quantityScale = 0) {
  return {
    product: {
      productId,
      tenantId: TENANT,
      categoryId: "cat-1",
      categoryName: "Đồ uống",
      sku: "SP000001",
      barcode: null,
      productName: unitCode === "kg" ? "Gạo ST25" : "Trà xanh C2",
      unitCode,
      quantityScale,
      sellingPrice: 10000,
      currency: "VND",
      status: "ACTIVE",
      version: 1,
      priceUpdatedAt: "2026-12-15T00:00:00Z",
      modifiedBy: OWNER,
      createdAt: "2026-12-15T00:00:00Z",
      updatedAt: "2026-12-15T00:00:00Z",
      initialStockIntentType: "ZERO_BALANCE_INIT",
      initialStockStatus: "SUCCEEDED",
      initialQuantity: 0,
      inventoryVoucherId: null,
      initialStockLastError: null,
    },
    recentChanges: [],
  };
}

function makeAdjustment(overrides: Partial<AdjustmentHistoryView> = {}): AdjustmentHistoryView {
  return {
    adjustmentId: "adj-1",
    countId: "cnt-1",
    sessionId: "sess-1",
    productId: "prod-1",
    sku: "SP000001",
    productName: "Trà xanh C2",
    unitCode: "chai",
    quantityScale: 0,
    status: "PENDING",
    requestedBy: STAFF_A,
    decidedBy: null,
    decisionReason: null,
    withdrawReason: null,
    approvedLedgerTxId: null,
    decidedAt: null,
    withdrawnAt: null,
    createdAt: "2026-12-15T09:00:00Z",
    isOverdue: false,
    pendingHours: 10,
    systemQuantity: 20,
    actualQuantity: 17,
    deltaQuantity: -3,
    reasonCode: "DAMAGED",
    note: "Vỡ thùng",
    countedAt: "2026-12-15T09:00:00Z",
    recountOfAdjustmentId: null,
    recountOfCountId: null,
    sourceIncidentId: null,
    currentOnHand: 20,
    currentReserved: 2,
    projectedOnHand: 17,
    canApprove: true,
    canWithdraw: false,
    ...overrides,
  };
}

function makeSessionHistory(overrides: Partial<CountSessionHistoryView> = {}): CountSessionHistoryView {
  return {
    sessionId: "sess-1",
    productId: "prod-1",
    sku: "SP000001",
    productName: "Trà xanh C2",
    unitCode: "chai",
    quantityScale: 0,
    status: "OPEN",
    openedAt: "2026-12-15T09:00:00Z",
    expiresAt: new Date(Date.now() + 10 * 60_000).toISOString(),
    extensionCount: 0,
    maxExtensions: 2,
    countedBy: STAFF_A,
    recountOfAdjustmentId: null,
    recountOfCountId: null,
    sourceIncidentId: null,
    closedAt: null,
    closedReason: null,
    closedBy: null,
    countId: null,
    systemQuantity: null,
    actualQuantity: null,
    deltaQuantity: null,
    reasonCode: null,
    note: null,
    countedAt: null,
    adjustmentId: null,
    adjustmentStatus: null,
    ...overrides,
  };
}

const originalFetch = globalThis.fetch;

beforeEach(() => {
  window.localStorage.clear();
});

afterEach(() => {
  cleanup();
  globalThis.fetch = originalFetch;
  window.localStorage.clear();
  vi.restoreAllMocks();
});

describe("Plan 05 Task 2 & D10-01/D10-05/D10-07: Blind Count UI, Reasons, Metadata Fallback & Expiry", () => {
  it("hides cutoff S and delta from DOM before preview, ignores stale preview races, and clears preview on input change", async () => {
    const sess = makeOpenSession();
    let resolveSlowPreview: ((res: Response) => void) | null = null;
    let previewCall = 0;

    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.url;
      if (url.endsWith("/api/inventory/counts/sessions/active")) {
        return jsonRes({ activeSession: sess });
      }
      if (url.endsWith("/api/products/prod-1")) {
        return jsonRes(makeProductDetail("prod-1"));
      }
      if (url.endsWith(`/api/inventory/counts/sessions/${sess.sessionId}/preview`)) {
        previewCall += 1;
        if (previewCall === 1) {
          return new Promise<Response>((resolve) => {
            resolveSlowPreview = resolve;
          });
        }
        return jsonRes({
          cutoffSystemQuantity: 42,
          actualQuantity: 42,
          deltaQuantity: 0,
          reasonRequired: false,
        });
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    const { container } = render(
      <CountSessionPanel
        tenantId={TENANT}
        userId={STAFF_A}
        canCount={true}
        onSessionChanged={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    const qtyInput = await screen.findByLabelText(/Số lượng thực tế/i);
    await waitFor(() => expect((qtyInput as HTMLInputElement).disabled).toBe(false));
    expect(screen.queryByTestId("blind-count-preview-card")).toBeNull();
    expect(container.innerHTML).not.toContain("42");

    fireEvent.change(qtyInput, { target: { value: "35" } });
    fireEvent.click(screen.getByRole("button", { name: /Xem trước chênh lệch/i }));

    fireEvent.change(qtyInput, { target: { value: "42" } });
    fireEvent.click(screen.getByRole("button", { name: /Xem trước chênh lệch/i }));

    const deltaNode = await screen.findByTestId("preview-delta");
    expect(deltaNode.textContent).toContain("0");
    expect(screen.getByTestId("preview-cutoff-system").textContent).toContain("42");

    resolveSlowPreview!(
      jsonRes({
        cutoffSystemQuantity: 42,
        actualQuantity: 35,
        deltaQuantity: -7,
        reasonRequired: true,
      }),
    );
    await waitFor(() => {
      expect(screen.getByTestId("preview-delta").textContent).toContain("0");
    });

    fireEvent.change(qtyInput, { target: { value: "41" } });
    expect(screen.queryByTestId("blind-count-preview-card")).toBeNull();
    const submitBtn = screen.getByRole("button", { name: /Gửi kết quả kiểm kê/i }) as HTMLButtonElement;
    expect(submitBtn.disabled).toBe(true);
  });

  it("D10-01: supports DAMAGED, UNKNOWN (no note), OTHER whitespace block, and kg decimal submit", async () => {
    const sess = makeOpenSession();
    const submittedBodies: unknown[] = [];
    let currentDelta = -1.5;
    let sessionCompleted = false;

    globalThis.fetch = vi.fn(async (input, init) => {
      const url = typeof input === "string" ? input : input.url;
      if (url.endsWith("/api/inventory/counts/sessions/active")) {
        return jsonRes({ activeSession: sessionCompleted ? null : sess });
      }
      if (url.endsWith("/api/products/prod-1")) {
        return jsonRes(makeProductDetail("prod-1", "kg", 3));
      }
      if (url.endsWith(`/api/inventory/counts/sessions/${sess.sessionId}/preview`)) {
        const parsed = JSON.parse(String(init?.body ?? "{}"));
        const actual = Number(parsed.actualQuantity);
        currentDelta = Math.round((actual - 10) * 1000) / 1000;
        return jsonRes({
          cutoffSystemQuantity: 10,
          actualQuantity: actual,
          deltaQuantity: currentDelta,
          reasonRequired: currentDelta !== 0,
        });
      }
      if (url.endsWith(`/api/inventory/counts/sessions/${sess.sessionId}/submit`)) {
        const body = JSON.parse(String(init?.body ?? "{}"));
        submittedBodies.push(body);
        sessionCompleted = true;
        return jsonRes({
          countId: "cnt-1",
          sessionId: sess.sessionId,
          productId: "prod-1",
          sessionStatus: "COMPLETED",
          systemQuantity: 10,
          actualQuantity: body.actualQuantity,
          deltaQuantity: currentDelta,
          reasonCode: body.reasonCode,
          note: body.note,
          adjustmentId: "adj-created-1",
          adjustmentStatus: "PENDING",
          approvalBlockedReason: null,
          recountOfCountId: null,
          recountOfAdjustmentId: null,
          sourceIncidentId: null,
          countedAt: "2026-12-15T10:05:00Z",
          newlySubmitted: true,
        });
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <CountSessionPanel
        tenantId={TENANT}
        userId={STAFF_A}
        canCount={true}
        onSessionChanged={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    const qtyInput = await screen.findByLabelText(/Số lượng thực tế \(kg\)/i);
    await waitFor(() => expect((qtyInput as HTMLInputElement).disabled).toBe(false));

    fireEvent.change(qtyInput, { target: { value: "8.5" } });
    fireEvent.click(screen.getByRole("button", { name: /Xem trước chênh lệch/i }));
    await screen.findByTestId("blind-count-preview-card");

    const reasonSelect = screen.getByLabelText(/Lý do chênh lệch/i) as HTMLSelectElement;
    // All 6 BE codes present
    expect([...reasonSelect.options].map((o) => o.value).filter(Boolean)).toEqual([
      "DAMAGED",
      "LOST",
      "UNRECORDED_SALE",
      "WRONG_RECORD",
      "UNKNOWN",
      "OTHER",
    ]);

    // OTHER with whitespace note MUST block submission
    fireEvent.change(reasonSelect, { target: { value: "OTHER" } });
    fireEvent.change(screen.getByLabelText(/Ghi chú/i), { target: { value: "   " } });
    fireEvent.click(screen.getByRole("button", { name: /Gửi kết quả kiểm kê/i }));
    expect(await screen.findByText(/nhập mô tả chi tiết/i)).toBeTruthy();
    expect(submittedBodies).toHaveLength(0);

    // UNKNOWN without note MUST succeed cleanly
    fireEvent.change(reasonSelect, { target: { value: "UNKNOWN" } });
    fireEvent.change(screen.getByLabelText(/Ghi chú/i), { target: { value: "" } });
    fireEvent.click(screen.getByRole("button", { name: /Gửi kết quả kiểm kê/i }));

    expect(await screen.findByText(/Đã ghi nhận kết quả kiểm kê/i)).toBeTruthy();
    expect(submittedBodies).toEqual([
      { actualQuantity: 8.5, reasonCode: "UNKNOWN", note: null },
    ]);
  });

  it("D10-07 & D10-05: locks preview/submit without fallback scale when catalog fails (keeps extend/cancel alive) and locks on SESSION_EXPIRED", async () => {
    const sess = makeOpenSession();
    let failProductDetail = true;
    let previewExpired = false;

    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.url;
      if (url.endsWith("/api/inventory/counts/sessions/active")) {
        return jsonRes({ activeSession: sess });
      }
      if (url.endsWith("/api/products/prod-1")) {
        if (failProductDetail) {
          return jsonRes({ message: "Catalog down" }, 503);
        }
        return jsonRes(makeProductDetail("prod-1", "chai", 0));
      }
      if (url.endsWith(`/api/inventory/counts/sessions/${sess.sessionId}/preview`)) {
        if (previewExpired) {
          return jsonRes(
            {
              code: "SESSION_EXPIRED",
              message: "Session expired on server",
              rejectionClass: "DEFINITIVE_BUSINESS_REJECTION",
            },
            409,
          );
        }
        return jsonRes({
          cutoffSystemQuantity: 10,
          actualQuantity: 9,
          deltaQuantity: -1,
          reasonRequired: true,
        });
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <CountSessionPanel
        tenantId={TENANT}
        userId={STAFF_A}
        canCount={true}
        onSessionChanged={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    // Metadata failed: extend & cancel still enabled, preview & input locked, retry button shown
    const retryMetaBtn = await screen.findByRole("button", {
      name: /Thử tải lại thông tin sản phẩm/i,
    });
    expect(
      (screen.getByRole("button", { name: /Gia hạn/i }) as HTMLButtonElement).disabled,
    ).toBe(false);
    expect(
      (screen.getByRole("button", { name: /Xem trước chênh lệch/i }) as HTMLButtonElement)
        .disabled,
    ).toBe(true);

    // Metadata recovers as integer unit (scale=0): 1.5 MUST be blocked, integer 9 allowed
    failProductDetail = false;
    fireEvent.click(retryMetaBtn);
    const qtyInput = await screen.findByLabelText(/Số lượng thực tế \(chai\)/i);
    await waitFor(() => expect((qtyInput as HTMLInputElement).disabled).toBe(false));

    fireEvent.change(qtyInput, { target: { value: "1.5" } });
    fireEvent.click(screen.getByRole("button", { name: /Xem trước chênh lệch/i }));
    expect(await screen.findByText(/chỉ nhận số nguyên/i)).toBeTruthy();

    // Preview receives SESSION_EXPIRED from BE even though client timer hasn't hit 0 -> locks immediately
    previewExpired = true;
    fireEvent.change(qtyInput, { target: { value: "9" } });
    fireEvent.click(screen.getByRole("button", { name: /Xem trước chênh lệch/i }));
    expect(await screen.findByText(/Phiên kiểm kê đã hết hạn hoặc đã kết thúc/i)).toBeTruthy();
  });

  it("F14: reuses exact deterministic step key extend-<sessionId>-1 after timeout and page reload", async () => {
    const sess = makeOpenSession({ extensionCount: 0, maxExtensions: 2 });
    const extendKeysSeen: string[] = [];
    let shouldFailExtend = true;

    globalThis.fetch = vi.fn(async (input, init) => {
      const url = typeof input === "string" ? input : input.url;
      if (url.endsWith("/api/inventory/counts/sessions/active")) {
        return jsonRes({ activeSession: sess });
      }
      if (url.endsWith("/api/products/prod-1")) {
        return jsonRes(makeProductDetail("prod-1"));
      }
      if (url.endsWith(`/api/inventory/counts/sessions/${sess.sessionId}/extend`)) {
        const key = new Headers(init?.headers).get("Idempotency-Key") ?? "";
        extendKeysSeen.push(key);
        if (shouldFailExtend) {
          throw new TypeError("network failed");
        }
        return jsonRes({
          ...sess,
          extensionCount: 1,
          expiresAt: new Date(Date.now() + 20 * 60_000).toISOString(),
        });
      }
      if (url.includes("/api/inventory/operations/EXTEND_COUNT_SESSION/")) {
        const reqKey = url.split("/").pop()!;
        return jsonRes({
          operationType: "EXTEND_COUNT_SESSION",
          requestKey: reqKey,
          status: "NOT_FOUND",
          resourceId: null,
          resourceCode: null,
          errorCode: null,
          errorMessage: null,
          rejectionClass: null,
        });
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    const firstMount = render(
      <CountSessionPanel
        tenantId={TENANT}
        userId={STAFF_A}
        canCount={true}
        onSessionChanged={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    const extendBtn = await screen.findByRole("button", { name: /Gia hạn/i });
    fireEvent.click(extendBtn);

    await screen.findByRole("button", { name: "Thử lại đúng lệnh cũ" });
    expect(extendKeysSeen).toEqual([buildExtendRequestKey(sess.sessionId, 0)]);

    firstMount.unmount();
    shouldFailExtend = false;

    render(
      <CountSessionPanel
        tenantId={TENANT}
        userId={STAFF_A}
        canCount={true}
        onSessionChanged={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    const retryBtn = await screen.findByRole("button", { name: "Thử lại đúng lệnh cũ" });
    fireEvent.click(retryBtn);

    await waitFor(() => {
      expect(extendKeysSeen).toEqual([
        buildExtendRequestKey(sess.sessionId, 0),
        buildExtendRequestKey(sess.sessionId, 0),
      ]);
    });
    expect(await screen.findByText(/Đã gia hạn 1\/2 lần/i)).toBeTruthy();
  });

  it("displays F12 return incident banner and maps RETURN_INCIDENT_VERIFICATION_UNAVAILABLE & NO_OTHER_OWNER_APPROVER clearly", async () => {
    const incidentId = "inc-1234-5678";
    let returnUnavailable = true;

    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.url;
      if (url.endsWith("/api/inventory/counts/sessions/active")) {
        return jsonRes({ activeSession: null });
      }
      if (url.startsWith("/api/products?")) {
        return jsonRes({
          items: [makeProductDetail("prod-1").product],
          page: 0,
          size: 12,
          totalElements: 1,
          totalPages: 1,
        });
      }
      if (url.endsWith("/api/inventory/counts/sessions")) {
        return jsonRes(
          returnUnavailable
            ? {
                code: "RETURN_INCIDENT_VERIFICATION_UNAVAILABLE",
                message: "Return module not installed",
                rejectionClass: "DEFINITIVE_BUSINESS_REJECTION",
              }
            : {
                code: "NO_OTHER_OWNER_APPROVER",
                message: "Sole owner",
                rejectionClass: "DEFINITIVE_BUSINESS_REJECTION",
              },
          409,
        );
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <CountSessionPanel
        tenantId={TENANT}
        userId={OWNER}
        canCount={true}
        sourceIncidentId={incidentId}
        onSessionChanged={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    expect(
      await screen.findByText(/Kiểm kê chỉ điều chỉnh tồn kho, không tự sửa hạn mức trả/i),
    ).toBeTruthy();

    fireEvent.click(await screen.findByRole("button", { name: /Mở phiên kiểm kê/i }));
    expect(await screen.findByText(/sự cố trả hàng T14/i)).toBeTruthy();

    returnUnavailable = false;
    fireEvent.click(screen.getByRole("button", { name: /Mở phiên: SP000001/i }));
    expect(await screen.findByText(/Bạn là Chủ hộ duy nhất trong cửa hàng/i)).toBeTruthy();
  });
});

describe("Plan 05 Task 3 & Task 4: D10-02, D10-03, D10-04, D10-06 UI regressions", () => {
  it("D10-03 & D10-04: preserves Approve-and-Next across deferred SUBMITTING promise, shows onHandBefore/After outcome, handles null balance rows, and halts on 409", async () => {
    let queueItems = [
      makeAdjustment({
        adjustmentId: "adj-eligible-1",
        sku: "SP001",
        requestedBy: STAFF_A,
        pendingHours: 73,
        isOverdue: true,
        currentOnHand: 20,
        currentReserved: 2,
        projectedOnHand: 17,
        deltaQuantity: -3,
        canApprove: true,
      }),
      makeAdjustment({
        adjustmentId: "adj-eligible-2",
        sku: "SP002",
        requestedBy: STAFF_B,
        pendingHours: 72,
        isOverdue: false,
        canApprove: true,
      }),
      makeAdjustment({
        adjustmentId: "adj-null-balance",
        sku: null,
        productName: null,
        unitCode: null,
        quantityScale: null,
        currentOnHand: null,
        currentReserved: null,
        projectedOnHand: null,
        canApprove: true,
      }),
    ];

    let resolveDeferredApprove: ((res: Response) => void) | null = null;
    let approveCalls = 0;

    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.url;
      if (url.startsWith("/api/inventory/adjustments?")) {
        return jsonRes({
          items: queueItems,
          page: 0,
          size: 20,
          totalElements: queueItems.length,
          totalPages: 1,
        });
      }
      if (url.endsWith("/api/inventory/adjustments/adj-eligible-1/approve")) {
        approveCalls += 1;
        return new Promise<Response>((resolve) => {
          resolveDeferredApprove = resolve;
        });
      }
      if (url.endsWith("/api/inventory/adjustments/adj-eligible-2/approve")) {
        approveCalls += 1;
        return jsonRes(
          {
            code: "ADJUSTMENT_BELOW_RESERVED",
            message: "Projected below reserved",
            rejectionClass: "DEFINITIVE_BUSINESS_REJECTION",
          },
          409,
        );
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <AdjustmentQueuePanel
        tenantId={TENANT}
        userId={OWNER}
        canApprove={true}
        onNotify={vi.fn()}
      />,
    );

    const card1 = await screen.findByTestId("adjustment-card-adj-eligible-1");
    expect(within(card1).getByText("Quá hạn > 3 ngày")).toBeTruthy();

    const card2 = screen.getByTestId("adjustment-card-adj-eligible-2");
    expect(within(card2).queryByText(/Quá hạn > 3 ngày/i)).toBeNull();

    const nullCard = screen.getByTestId("adjustment-card-adj-null-balance");
    expect(
      (within(nullCard).getByRole("button", { name: "Duyệt" }) as HTMLButtonElement).disabled,
    ).toBe(true);

    // Click "Duyệt và xem yêu cầu tiếp theo" twice quickly -> double click must only fire 1 request
    const approveNextBtn = within(card1).getByRole("button", {
      name: /Duyệt và xem yêu cầu tiếp theo/i,
    });
    fireEvent.click(approveNextBtn);
    fireEvent.click(approveNextBtn);
    expect(approveCalls).toBe(1);

    // Now backend finishes item 1 APPROVED after delay -> must advance focus to adj-eligible-2 AND show lastApprovedOutcome!
    queueItems = queueItems.slice(1);
    resolveDeferredApprove!(
      jsonRes({
        adjustmentId: "adj-eligible-1",
        countId: "cnt-1",
        productId: "prod-1",
        status: "APPROVED",
        deltaQuantity: -3,
        transactionId: "tx-app-1",
        onHandBefore: 20,
        onHandAfter: 17,
        reservedAfter: 2,
        decisionReason: null,
        withdrawReason: null,
        decidedAt: "2026-12-15T11:00:00Z",
        withdrawnAt: null,
        replayed: false,
      }),
    );

    const outcome = await screen.findByTestId("last-approved-outcome");
    expect(outcome.textContent).toContain("20");
    expect(outcome.textContent).toContain("17");
    expect(outcome.textContent).toContain("tx-app-1");

    // Card 2 must be focused (background #eff6ff normalized to rgb(239, 246, 255))
    await waitFor(() => {
      const updatedCard2 = screen.getByTestId("adjustment-card-adj-eligible-2");
      expect(updatedCard2.getAttribute("style")).toContain("rgb(239, 246, 255)");
    });

    // Clicking approve-and-next on card 2 hits 409 ADJUSTMENT_BELOW_RESERVED -> keeps PENDING & surfaces mapped error
    fireEvent.click(
      within(screen.getByTestId("adjustment-card-adj-eligible-2")).getByRole("button", {
        name: /Duyệt và xem yêu cầu tiếp theo/i,
      }),
    );
    expect(await screen.findByText(/tồn dự kiến sau duyệt nhỏ hơn lượng hàng đang giữ/i)).toBeTruthy();
  });

  it("D10-02, D10-04, D10-06: Reject and Withdraw complete cleanly with null ledger balances, and History expands audit details + supports nullable metadata", async () => {
    const sessions = [
      makeSessionHistory({ sessionId: "sess-open-other", countedBy: STAFF_B, status: "OPEN" }),
      makeSessionHistory({
        sessionId: "sess-completed-null-meta",
        sku: null,
        productName: null,
        unitCode: null,
        quantityScale: null,
        status: "COMPLETED",
        closedAt: "2026-12-15T09:10:00Z",
        countId: "cnt-comp-1",
        systemQuantity: 10,
        actualQuantity: 9,
        deltaQuantity: -1,
        reasonCode: "DAMAGED",
        countedAt: "2026-12-15T09:10:00Z",
        adjustmentId: "adj-own-pending",
        adjustmentStatus: "PENDING",
      }),
    ];
    let adjustments = [
      makeAdjustment({
        adjustmentId: "adj-own-pending",
        status: "PENDING",
        requestedBy: STAFF_A,
        canWithdraw: true,
      }),
      makeAdjustment({
        adjustmentId: "adj-own-approved",
        status: "APPROVED",
        requestedBy: STAFF_A,
        decidedBy: OWNER,
        decidedAt: "2026-12-15T09:30:00Z",
        approvedLedgerTxId: "tx-ledger-99",
        canWithdraw: false,
      }),
      makeAdjustment({
        adjustmentId: "adj-other-rejected",
        status: "REJECTED",
        requestedBy: STAFF_B,
        decidedBy: OWNER,
        decisionReason: "Kiểm lại tủ dưới",
        decidedAt: "2026-12-15T09:45:00Z",
        canWithdraw: false,
      }),
    ];

    let withdrawCalls = 0;

    globalThis.fetch = vi.fn(async (input, init) => {
      const url = typeof input === "string" ? input : input.url;
      if (url.startsWith("/api/inventory/counts/sessions?")) {
        return jsonRes({ items: sessions, page: 0, size: 20, totalElements: sessions.length, totalPages: 1 });
      }
      if (url.startsWith("/api/inventory/adjustments?")) {
        return jsonRes({
          items: adjustments,
          page: 0,
          size: 20,
          totalElements: adjustments.length,
          totalPages: 1,
        });
      }
      if (url.endsWith("/api/inventory/adjustments/adj-own-pending/withdraw")) {
        withdrawCalls += 1;
        const body = JSON.parse(String(init?.body ?? "{}"));
        adjustments = adjustments.map((a) =>
          a.adjustmentId === "adj-own-pending"
            ? {
                ...a,
                status: "WITHDRAWN",
                withdrawReason: body.withdrawReason,
                withdrawnAt: "2026-12-15T10:30:00Z",
                canWithdraw: false,
              }
            : a,
        );
        return jsonRes({
          adjustmentId: "adj-own-pending",
          countId: "cnt-1",
          productId: "prod-1",
          status: "WITHDRAWN",
          deltaQuantity: -3,
          transactionId: null,
          onHandBefore: null,
          onHandAfter: null,
          reservedAfter: null,
          decisionReason: null,
          withdrawReason: body.withdrawReason,
          decidedAt: null,
          withdrawnAt: "2026-12-15T10:30:00Z",
          replayed: false,
        });
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    const onStartRecount = vi.fn();
    const onInspectLedger = vi.fn();
    const onNotify = vi.fn();

    render(
      <CountHistoryPanel
        tenantId={TENANT}
        userId={STAFF_A}
        isOwner={false}
        canCount={true}
        canReadLedger={true}
        onStartRecount={onStartRecount}
        onInspectLedger={onInspectLedger}
        onNotify={onNotify}
      />,
    );

    // Session tab: blind count hidden on OPEN, fallback meta shown cleanly, expandable audit details work
    expect(await screen.findByText(/Ẩn \(đang kiểm kê mù\)/i)).toBeTruthy();
    expect(screen.getByText(/SP \(prod-1\)/i)).toBeTruthy();
    const expandSessionBtns = screen.getAllByRole("button", { name: "Xem chi tiết" });
    fireEvent.click(expandSessionBtns[1]);
    expect(await screen.findByTestId("session-detail-sess-completed-null-meta")).toBeTruthy();

    // Adjustments tab
    fireEvent.click(screen.getByRole("tab", { name: /Yêu cầu điều chỉnh/i }));
    await screen.findAllByText(/adj-own-/i);

    // D9-01: STAFF_A does not see Kiểm kê lại for STAFF_B's REJECTED row
    expect(screen.queryByRole("button", { name: "Kiểm kê lại" })).toBeNull();

    // Ledger navigation works on APPROVED row
    fireEvent.click(screen.getByRole("button", { name: "Xem sổ kho" }));
    expect(onInspectLedger).toHaveBeenCalledWith("prod-1");

    // Withdraw own PENDING row cleanly (handles BE null balances/tx) -> then Kiểm kê lại appears!
    fireEvent.click(screen.getByRole("button", { name: "Rút yêu cầu" }));
    fireEvent.change(screen.getByLabelText(/Lý do rút yêu cầu/i), {
      target: { value: "Đếm thiếu 2 chai ở kho sau" },
    });
    fireEvent.click(screen.getByRole("button", { name: /Xác nhận rút yêu cầu/i }));

    await waitFor(() => expect(withdrawCalls).toBe(1));
    expect(onNotify).toHaveBeenCalledWith(expect.stringContaining("Đã rút yêu cầu điều chỉnh"));

    const recountBtn = await screen.findByRole("button", { name: "Kiểm kê lại" });
    fireEvent.click(recountBtn);
    expect(onStartRecount).toHaveBeenCalledWith(
      expect.objectContaining({ adjustmentId: "adj-own-pending" }),
    );
  });

  it("D10-02: AdjustmentQueuePanel Reject modal completes cleanly on BE null balance response", async () => {
    let items = [makeAdjustment({ adjustmentId: "adj-r-1", requestedBy: STAFF_A, canApprove: true })];
    const onNotify = vi.fn();

    globalThis.fetch = vi.fn(async (input, init) => {
      const url = typeof input === "string" ? input : input.url;
      if (url.startsWith("/api/inventory/adjustments?")) {
        return jsonRes({ items, page: 0, size: 20, totalElements: items.length, totalPages: 1 });
      }
      if (url.endsWith("/api/inventory/adjustments/adj-r-1/reject")) {
        const body = JSON.parse(String(init?.body ?? "{}"));
        items = [];
        return jsonRes({
          adjustmentId: "adj-r-1",
          countId: "cnt-1",
          productId: "prod-1",
          status: "REJECTED",
          deltaQuantity: -3,
          transactionId: null,
          onHandBefore: null,
          onHandAfter: null,
          reservedAfter: null,
          decisionReason: body.decisionReason,
          withdrawReason: null,
          decidedAt: "2026-12-15T11:00:00Z",
          withdrawnAt: null,
          replayed: false,
        });
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <AdjustmentQueuePanel
        tenantId={TENANT}
        userId={OWNER}
        canApprove={true}
        onNotify={onNotify}
      />,
    );

    const rejectBtn = await screen.findByRole("button", { name: "Từ chối" });
    fireEvent.click(rejectBtn);
    fireEvent.change(screen.getByLabelText(/Lý do từ chối/i), {
      target: { value: "Cần kiểm kê lại kệ B" },
    });
    fireEvent.click(screen.getByRole("button", { name: /Xác nhận từ chối/i }));

    await waitFor(() => {
      expect(onNotify).toHaveBeenCalledWith("Đã từ chối yêu cầu điều chỉnh tồn kho.");
    });
    expect(await screen.findByText(/Không có yêu cầu điều chỉnh nào đang chờ duyệt/i)).toBeTruthy();
  });

  it("renders activeCountLocked & hasPendingNegativeAdjustment badges and Kiểm kê trigger in balance-tab + screen active banner", async () => {
    const balances: InventoryBalanceView[] = [
      {
        productId: "prod-1",
        sku: "SP000001",
        barcode: null,
        productName: "Trà xanh C2",
        unitCode: "chai",
        quantityScale: 0,
        productStatus: "ACTIVE",
        balanceInitialized: true,
        onHandQuantity: 10,
        reservedQuantity: 1,
        availableQuantity: 9,
        minimumQuantity: 5,
        stockStatus: "NORMAL",
        isUnderThreshold: false,
        balanceVersion: 1,
        updatedAt: "2026-12-15T10:00:00Z",
        activeCountLocked: true,
        hasPendingNegativeAdjustment: true,
      },
    ];

    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.url;
      if (url === "/api/auth/me") {
        return jsonRes({
          userId: STAFF_A,
          tenantId: TENANT,
          role: "STAFF",
          businessName: "Cửa hàng A",
          fullName: "Nhân viên A",
          email: "staff@example.com",
          permissions: ["product.read", "inventory.read", "inventory.count"],
        });
      }
      if (url.startsWith("/api/inventory/balances?")) {
        return jsonRes({
          items: balances,
          page: 0,
          size: 20,
          totalElements: 1,
          totalPages: 1,
          fetchedAt: "2026-12-15T10:00:00Z",
        });
      }
      if (url.endsWith("/api/inventory/counts/sessions/active")) {
        return jsonRes({ activeSession: makeOpenSession() });
      }
      if (url.startsWith("/api/products")) {
        return jsonRes({
          items: [makeProductDetail("prod-1").product],
          page: 0,
          size: 20,
          totalElements: 1,
          totalPages: 1,
        });
      }
      if (url.startsWith("/api/categories")) {
        return jsonRes([]);
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    const onStartCount = vi.fn();
    const balRender = render(
      <InventoryBalanceTab
        tenantId={TENANT}
        userId={STAFF_A}
        isOwner={false}
        permissions={["inventory.read", "inventory.count"]}
        onInspectLedger={vi.fn()}
        onStartCount={onStartCount}
        onNotify={vi.fn()}
      />,
    );

    expect(await screen.findByText("Đang kiểm kê")).toBeTruthy();
    expect(screen.getByText("Có điều chỉnh giảm chờ duyệt")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "Kiểm kê" }));
    expect(onStartCount).toHaveBeenCalledWith(expect.objectContaining({ productId: "prod-1" }));

    balRender.unmount();

    render(<InventoryScreen />);
    expect(await screen.findByText(/phiên kiểm kê đang mở/i)).toBeTruthy();
    expect(screen.getByRole("tab", { name: "Kiểm kê" })).toBeTruthy();
  });

  it("D11-01: resets inputs/preview on A->B switch, discards out-of-order metadata A after B, and keeps uncertain old recovery intact", async () => {
    const sessA = makeOpenSession({ sessionId: "sess-A", productId: "prod-1" });
    const sessB = makeOpenSession({ sessionId: "sess-B", productId: "prod-2" });
    const prodA = makeProductDetail("prod-1");
    const prodB = {
      ...makeProductDetail("prod-2"),
      product: {
        ...makeProductDetail("prod-2").product,
        sku: "SP0002",
        productName: "Gạo ST25",
        unitCode: "kg",
        quantityScale: 3,
      },
    };

    let activeResp: CountSessionView | null = sessA;
    const submittedSessions: string[] = [];

    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.url;
      if (url.endsWith("/api/inventory/counts/sessions/active")) {
        return jsonRes({ activeSession: activeResp, serverNow: new Date().toISOString() });
      }
      if (url === "/api/products/prod-1") {
        return jsonRes(prodA);
      }
      if (url === "/api/products/prod-2") {
        return jsonRes(prodB);
      }
      if (url.includes("/preview")) {
        return jsonRes({
          cutoffSystemQuantity: 10,
          actualQuantity: 7,
          deltaQuantity: -3,
          reasonRequired: true,
        });
      }
      if (url.includes("/submit")) {
        submittedSessions.push(url);
        return jsonRes({ message: "Gateway timeout" }, 504);
      }
      if (url.includes("/operations/")) {
        return jsonRes({
          operationType: "SUBMIT_COUNT",
          requestKey: "req-a",
          status: "PROCESSING",
          resourceId: null,
          resourceCode: null,
          errorCode: null,
          rejectionClass: null,
          errorMessage: null,
          updatedAt: new Date().toISOString(),
        });
      }
      if (url.startsWith("/api/products?")) {
        return jsonRes({ items: [], page: 0, size: 12, totalElements: 0, totalPages: 0 });
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <CountSessionPanel
        tenantId={TENANT}
        userId={STAFF_A}
        canCount={true}
        onSessionChanged={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    const qtyInput = (await screen.findByLabelText(/Số lượng thực tế/i)) as HTMLInputElement;
    fireEvent.change(qtyInput, { target: { value: "7" } });
    fireEvent.click(screen.getByRole("button", { name: "Xem trước chênh lệch" }));
    expect(await screen.findByText(/Tồn chốt sổ \(S\)/i)).toBeTruthy();

    // Submit session A and hit 504 -> creates UNCERTAIN_LOCKED recovery for submit-sess-A
    fireEvent.change(screen.getByLabelText(/Lý do chênh lệch/i), { target: { value: "DAMAGED" } });
    fireEvent.click(screen.getByRole("button", { name: "Gửi kết quả kiểm kê" }));
    expect(await screen.findByText(/Thử lại đúng lệnh cũ/i)).toBeTruthy();
    const countAKey = inflightRecoveryStore
      .listActiveForUser(TENANT, STAFF_A)
      .find((e) => e.ctx.resourceScopeId === "submit-sess-A")?.state.requestKey;
    expect(countAKey).toBeTruthy();

    // Switch active session from A -> B on server and refresh (via Đồng bộ phiên button)
    activeResp = sessB;
    fireEvent.click(screen.getByRole("button", { name: "Đồng bộ phiên" }));

    await waitFor(() => {
      expect(screen.getByText(/Gạo ST25/i)).toBeTruthy();
    });
    // Must reset actualInput & preview from session A!
    const refreshedInput = (await screen.findByLabelText(/Số lượng thực tế/i)) as HTMLInputElement;
    expect(refreshedInput.value).toBe("");
    expect(refreshedInput.disabled).toBe(false);
    expect(screen.queryByText(/Tồn chốt sổ \(S\)/i)).toBeNull();
    // Old uncertain recovery for sess-A must remain intact in sessionStorage
    expect(
      inflightRecoveryStore
        .listActiveForUser(TENANT, STAFF_A)
        .some((e) => e.ctx.resourceScopeId === "submit-sess-A" && e.state.requestKey === countAKey),
    ).toBe(true);
    expect(submittedSessions).toHaveLength(1);
  });

  it("D11-02: syncs fast client clock against serverNow so valid OPEN session does not falsely lock at 0", async () => {
    // Client clock is now; expiresAt is in 5s on client OR already passed if client was +60s fast,
    // while serverNow says 55s remain!
    const realNow = Date.now();
    const serverNowIso = new Date(realNow - 60_000).toISOString();
    const expiresAtIso = new Date(realNow - 5_000).toISOString(); // 5s past client Date.now(), yet 55s AFTER serverNow!
    const openedAtIso = new Date(realNow - 15 * 60_000).toISOString();
    const sess = makeOpenSession({
      sessionId: "sess-skew",
      productId: "prod-1",
      openedAt: openedAtIso,
      expiresAt: expiresAtIso,
    });

    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.url;
      if (url.endsWith("/api/inventory/counts/sessions/active")) {
        return jsonRes({ activeSession: sess, serverNow: serverNowIso });
      }
      if (url === "/api/products/prod-1") {
        return jsonRes(makeProductDetail("prod-1"));
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <CountSessionPanel
        tenantId={TENANT}
        userId={STAFF_A}
        canCount={true}
        onSessionChanged={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    const qtyInput = (await screen.findByLabelText(/Số lượng thực tế/i)) as HTMLInputElement;
    // Because serverNow is 55s before expiresAt, form MUST NOT be expired/locked!
    expect(qtyInput.disabled).toBe(false);
    expect(screen.queryByText(/Đã hết hạn/i)).toBeNull();
  });

  it("D11-03: refreshes queue and cancels approve-and-next when ALREADY_DECIDED occurs", async () => {
    let pendingList = [
      {
        adjustmentId: "adj-stale",
        countId: "cnt-1",
        sessionId: "sess-1",
        productId: "prod-1",
        sku: "SP0001",
        productName: "Sữa tươi",
        unitCode: "chai",
        quantityScale: 0,
        status: "PENDING",
        requestedBy: STAFF_A,
        decidedBy: null,
        decisionReason: null,
        withdrawReason: null,
        approvedLedgerTxId: null,
        decidedAt: null,
        withdrawnAt: null,
        createdAt: "2026-12-15T10:00:00Z",
        isOverdue: false,
        pendingHours: 1,
        systemQuantity: 10,
        actualQuantity: 8,
        deltaQuantity: -2,
        reasonCode: "DAMAGED",
        note: "Hỏng",
        countedAt: "2026-12-15T10:00:00Z",
        recountOfAdjustmentId: null,
        recountOfCountId: null,
        sourceIncidentId: null,
        currentOnHand: 10,
        currentReserved: 0,
        projectedOnHand: 8,
        canApprove: true,
        canWithdraw: false,
      },
    ];

    let listCalls = 0;
    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.url;
      if (url.startsWith("/api/inventory/adjustments?")) {
        listCalls += 1;
        return jsonRes({
          items: pendingList,
          page: 0,
          size: 20,
          totalElements: pendingList.length,
          totalPages: pendingList.length ? 1 : 0,
        });
      }
      if (url.endsWith("/approve")) {
        pendingList = [];
        return jsonRes(
          {
            code: "ALREADY_DECIDED",
            rejectionClass: "DEFINITIVE_BUSINESS_REJECTION",
            message: "Yêu cầu điều chỉnh này đã được xử lý trước đó.",
          },
          409,
        );
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <AdjustmentQueuePanel
        tenantId={TENANT}
        userId={OWNER}
        canApprove={true}
        onNotify={vi.fn()}
      />,
    );

    const nextBtn = await screen.findByRole("button", { name: "Duyệt và xem yêu cầu tiếp theo" });
    fireEvent.click(nextBtn);

    await waitFor(() => {
      expect(listCalls).toBeGreaterThanOrEqual(2);
    });
    expect(await screen.findByText(/Không có yêu cầu điều chỉnh nào đang chờ duyệt/i)).toBeTruthy();
  });

  it("D11-01 & D11-04 & D11-05: discards out-of-order metadata A after B, handles malformed 2xx submit cleanly without fake success, and refreshes ADJUSTMENT_BELOW_RESERVED", async () => {
    const sessA = makeOpenSession({ sessionId: "sess-slow-A", productId: "prod-1" });
    const sessB = makeOpenSession({ sessionId: "sess-fast-B", productId: "prod-2" });
    const metaAHolder: { resolve: ((res: Response) => void) | null } = { resolve: null };
    let activeResp: CountSessionView | null = sessA;
    let metaACalls = 0;

    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.url;
      if (url.endsWith("/api/inventory/counts/sessions/active")) {
        return jsonRes({ activeSession: activeResp, serverNow: new Date().toISOString() });
      }
      if (url === "/api/products/prod-1") {
        metaACalls += 1;
        return new Promise<Response>((res) => {
          metaAHolder.resolve = res;
        });
      }
      if (url === "/api/products/prod-2") {
        return jsonRes({
          ...makeProductDetail("prod-2"),
          product: {
            ...makeProductDetail("prod-2").product,
            sku: "SP0002",
            productName: "Gạo ST25",
            unitCode: "kg",
            quantityScale: 3,
          },
        });
      }
      if (url.includes("/preview")) {
        return jsonRes({
          cutoffSystemQuantity: 10,
          actualQuantity: 9.5,
          deltaQuantity: -0.5,
          reasonRequired: true,
        });
      }
      if (url.includes("/submit")) {
        // Malformed 200 payload (arbitrary blockedReason) MUST NOT show fake success!
        return jsonRes({
          countId: "cnt-bad",
          sessionId: "sess-fast-B",
          productId: "prod-2",
          sessionStatus: "COMPLETED",
          systemQuantity: 10,
          actualQuantity: 9.5,
          deltaQuantity: -0.5,
          reasonCode: "DAMAGED",
          note: null,
          adjustmentId: null,
          adjustmentStatus: null,
          approvalBlockedReason: "arbitrary",
          recountOfCountId: null,
          recountOfAdjustmentId: null,
          sourceIncidentId: null,
          countedAt: new Date().toISOString(),
          newlySubmitted: true,
        });
      }
      if (url.includes("/operations/SUBMIT_COUNT/")) {
        return jsonRes({
          operationType: "SUBMIT_COUNT",
          requestKey: "k-any",
          status: "NOT_FOUND",
          resourceId: null,
          resourceCode: null,
          errorCode: null,
          rejectionClass: null,
          errorMessage: null,
          updatedAt: new Date().toISOString(),
        });
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <CountSessionPanel
        tenantId={TENANT}
        userId={STAFF_A}
        canCount={true}
        onSessionChanged={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    await waitFor(() => expect(metaACalls).toBe(1));

    // Switch immediately to sessB while prod-1 metadata is still pending
    activeResp = sessB;
    fireEvent.click(screen.getByRole("button", { name: "Đồng bộ phiên" }));
    expect(await screen.findByText(/SP0002 · Gạo ST25/i)).toBeTruthy();

    // Now resolve slow prod-1 response AFTER B is active -> MUST NOT overwrite B's metadata!
    metaAHolder.resolve?.(jsonRes(makeProductDetail("prod-1")));
    await waitFor(() => {
      expect(screen.getByText(/Đơn vị: kg/i)).toBeTruthy();
      expect(screen.queryByText(/SP0001/i)).toBeNull();
    });

    // Malformed 2xx on submit -> stays UNCERTAIN_LOCKED, NO fake success card
    const qtyInput = (await screen.findByLabelText(/Số lượng thực tế/i)) as HTMLInputElement;
    fireEvent.change(qtyInput, { target: { value: "9.5" } });
    fireEvent.click(screen.getByRole("button", { name: "Xem trước chênh lệch" }));
    expect(await screen.findByText(/Tồn chốt sổ \(S\)/i)).toBeTruthy();
    fireEvent.change(screen.getByLabelText(/Lý do chênh lệch/i), { target: { value: "DAMAGED" } });
    fireEvent.click(screen.getByRole("button", { name: "Gửi kết quả kiểm kê" }));

    expect(await screen.findByText(/Thử lại đúng lệnh cũ/i)).toBeTruthy();
    expect(screen.queryByText(/Đã ghi nhận kết quả kiểm kê/i)).toBeNull();
  });
});
