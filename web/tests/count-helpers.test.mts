import { describe, it } from "node:test";
import assert from "node:assert/strict";
import {
  buildExtendRequestKey,
  canExtendSession,
  countSessionStatusLabel,
  adjustmentStatusLabel,
  discrepancyReasonLabel,
  DISCREPANCY_REASONS,
  formatRemainingDuration,
  formatWaitingDuration,
  getRemainingSeconds,
  isOverdueAdjustment,
  mapStockCountErrorMessage,
  normalizeCountQuantityInput,
  validateCountReason,
} from "../features/inventory/count-helpers.ts";
import {
  isAdjustmentDecisionResult,
  isAdjustmentHistoryView,
  isCountPreviewResult,
  isCountSessionHistoryView,
  isCountSessionView,
  isCountSubmissionResult,
  isOperationStatusViewFor,
} from "../lib/response-validators.ts";
import {
  createInflightRecoveryStore,
  createInitialSubmissionState,
  onUncertainOrTransientError,
} from "../lib/submission-guard.ts";

describe("count-helpers: time, extension, step keys & validation (D10-01, D10-05, D10-07)", () => {
  it("computes remaining seconds from wall-clock expiresAt without timer drift", () => {
    const expiresAt = "2026-12-15T10:15:00.000Z";
    assert.equal(getRemainingSeconds(expiresAt, Date.parse("2026-12-15T10:00:00.000Z")), 900);
    assert.equal(getRemainingSeconds(expiresAt, Date.parse("2026-12-15T10:14:30.400Z")), 30);
    assert.equal(getRemainingSeconds(expiresAt, Date.parse("2026-12-15T10:15:00.000Z")), 0);
    assert.equal(getRemainingSeconds(expiresAt, Date.parse("2026-12-15T10:20:00.000Z")), 0);
    assert.equal(formatRemainingDuration(0), "00:00");
    assert.equal(formatRemainingDuration(65), "01:05");
  });

  it("builds stable step-based idempotency key for extend and checks canExtendSession", () => {
    const sid = "11111111-1111-1111-1111-111111111111";
    assert.equal(buildExtendRequestKey(sid, 0), `extend-${sid}-1`);
    assert.equal(buildExtendRequestKey(sid, 1), `extend-${sid}-2`);

    assert.equal(
      canExtendSession({ status: "OPEN", extensionCount: 0, maxExtensions: 2 }),
      true,
    );
    assert.equal(
      canExtendSession({ status: "OPEN", extensionCount: 1, maxExtensions: 2 }),
      true,
    );
    assert.equal(
      canExtendSession({ status: "OPEN", extensionCount: 2, maxExtensions: 2 }),
      false,
    );
    assert.equal(
      canExtendSession({ status: "COMPLETED", extensionCount: 0, maxExtensions: 2 }),
      false,
    );
  });

  it("D10-01: supports exact 6 backend DiscrepancyReason codes and enforces UNKNOWN/OTHER rules", () => {
    const codes = DISCREPANCY_REASONS.map((r) => r.code);
    assert.deepEqual(codes, [
      "DAMAGED",
      "LOST",
      "UNRECORDED_SALE",
      "WRONG_RECORD",
      "UNKNOWN",
      "OTHER",
    ]);
    assert.equal(discrepancyReasonLabel("DAMAGED"), "Hàng hư hỏng");
    assert.equal(discrepancyReasonLabel("LOST"), "Hàng thất thoát");
    assert.equal(discrepancyReasonLabel("UNRECORDED_SALE"), "Bán hàng chưa ghi nhận");
    assert.equal(discrepancyReasonLabel("WRONG_RECORD"), "Ghi nhận sai số lượng");
    assert.equal(discrepancyReasonLabel("UNKNOWN"), "Chưa xác định nguyên nhân");
    assert.equal(discrepancyReasonLabel("OTHER"), "Khác");

    assert.equal(validateCountReason(0, null, null), null);
    assert.ok(validateCountReason(-2, null, null)?.includes("lý do"));
    for (const code of ["DAMAGED", "LOST", "UNRECORDED_SALE", "WRONG_RECORD", "UNKNOWN"] as const) {
      assert.equal(validateCountReason(-2, code, null), null);
      assert.equal(validateCountReason(-2, code, ""), null);
    }
    assert.ok(validateCountReason(-2, "OTHER", "")?.includes("chi tiết"));
    assert.ok(validateCountReason(3, "OTHER", "   \t  ")?.includes("chi tiết"));
    assert.equal(validateCountReason(3, "OTHER", "Kiểm tra lại thấy sót 3 lon trên kệ"), null);
    assert.ok(validateCountReason(1, "WRONG_RECORD", "x".repeat(501))?.includes("500"));
    assert.ok(validateCountReason(-2, "BREAKAGE", null)?.includes("hợp lệ"));
  });

  it("enforces overdue boundary strictly greater than 72h (3 days)", () => {
    assert.equal(isOverdueAdjustment(72, false), false);
    assert.equal(isOverdueAdjustment(73, false), true);
    assert.equal(isOverdueAdjustment(0, true), true);
    assert.equal(formatWaitingDuration(12), "Đang chờ 12 giờ");
    assert.equal(formatWaitingDuration(72), "Đang chờ 3 ngày");
    assert.equal(formatWaitingDuration(73), "Đang chờ 3 ngày 1 giờ (Quá hạn > 3 ngày)");
  });

  it("validates count input scale cleanly", () => {
    assert.deepEqual(normalizeCountQuantityInput("10", 0), { valid: true, value: 10 });
    assert.deepEqual(normalizeCountQuantityInput("0", 0), { valid: true, value: 0 });
    assert.deepEqual(normalizeCountQuantityInput("12.345", 3), { valid: true, value: 12.345 });
    assert.equal(normalizeCountQuantityInput("-1", 0).valid, false);
    assert.equal(normalizeCountQuantityInput("1.5", 0).valid, false);
    assert.equal(normalizeCountQuantityInput("1.2345", 3).valid, false);
    assert.equal(normalizeCountQuantityInput("", 0).valid, false);
  });

  it("D10-05: maps exact backend error codes cleanly in Vietnamese", () => {
    assert.equal(countSessionStatusLabel("OPEN"), "Đang kiểm kê");
    assert.equal(adjustmentStatusLabel("WITHDRAWN"), "Đã rút yêu cầu");
    assert.ok(mapStockCountErrorMessage("NO_OTHER_OWNER_APPROVER").includes("Chủ hộ"));
    assert.ok(mapStockCountErrorMessage("APPROVER_VERIFICATION_UNAVAILABLE").includes("xác minh"));
    assert.ok(mapStockCountErrorMessage("SESSION_EXPIRED").includes("hết hạn"));
    assert.ok(mapStockCountErrorMessage("ALREADY_DECIDED").includes("xử lý"));
    assert.ok(mapStockCountErrorMessage("ADJUSTMENT_BELOW_RESERVED").includes("đang giữ"));
    assert.ok(mapStockCountErrorMessage("RETURN_INCIDENT_VERIFICATION_UNAVAILABLE").includes("T14"));
    assert.ok(mapStockCountErrorMessage("USER_ALREADY_HAS_OPEN_SESSION").includes("phiên"));
    assert.ok(mapStockCountErrorMessage("MAX_EXTENSIONS_REACHED").includes("gia hạn"));
    assert.ok(mapStockCountErrorMessage("SESSION_ALREADY_CLOSED").includes("đóng"));
  });
});

describe("D10-01, D10-02, D10-04, D10-07: strict FE-BE contract & semantic validators", () => {
  it("validates Phase 2 operation lookup responses matching D9-02 resourceId rules", () => {
    const reqKey = "req-key-1";
    const sessId = "22222222-2222-2222-2222-222222222222";
    const adjId = "33333333-3333-3333-3333-333333333333";
    const countId = "44444444-4444-4444-4444-444444444444";

    assert.equal(
      isOperationStatusViewFor(
        "EXTEND_COUNT_SESSION",
        reqKey,
        {
          operationType: "EXTEND_COUNT_SESSION",
          requestKey: reqKey,
          status: "SUCCEEDED",
          resourceId: sessId,
          resourceCode: null,
          errorCode: null,
          errorMessage: null,
          rejectionClass: null,
        },
        sessId,
      ),
      true,
    );

    assert.equal(
      isOperationStatusViewFor("SUBMIT_COUNT", reqKey, {
        operationType: "SUBMIT_COUNT",
        requestKey: reqKey,
        status: "SUCCEEDED",
        resourceId: countId,
        resourceCode: null,
        errorCode: null,
        errorMessage: null,
        rejectionClass: null,
      }),
      true,
    );

    assert.equal(
      isOperationStatusViewFor(
        "APPROVE_ADJUSTMENT",
        reqKey,
        {
          operationType: "APPROVE_ADJUSTMENT",
          requestKey: reqKey,
          status: "SUCCEEDED",
          resourceId: "99999999-9999-9999-9999-999999999999",
          resourceCode: null,
          errorCode: null,
          errorMessage: null,
          rejectionClass: null,
        },
        adjId,
      ),
      false,
    );
  });

  it("D10-01 & D10-07: validates all 6 BE reason codes, decimal preview/submit consistency, and rejects legacy wrong enum", () => {
    assert.equal(
      isCountSessionView({
        sessionId: "s-1",
        productId: "p-1",
        status: "OPEN",
        openedAt: "2026-12-15T10:00:00Z",
        expiresAt: "2026-12-15T10:15:00Z",
        extensionCount: 0,
        maxExtensions: 2,
        recountOfAdjustmentId: null,
        recountOfCountId: null,
        sourceIncidentId: null,
        resumedExisting: false,
      }),
      true,
    );

    // Float-safe preview validation (0.1 + 0.2 vs 0.3 kg)
    assert.equal(
      isCountPreviewResult(
        {
          cutoffSystemQuantity: 0.2,
          actualQuantity: 0.3,
          deltaQuantity: 0.1,
          reasonRequired: true,
        },
        0.3,
      ),
      true,
    );

    // Reject preview math mismatch or wrong actualQuantity
    assert.equal(
      isCountPreviewResult(
        {
          cutoffSystemQuantity: 10,
          actualQuantity: 8,
          deltaQuantity: -1,
          reasonRequired: true,
        },
        8,
      ),
      false,
    );

    for (const reason of [
      "DAMAGED",
      "LOST",
      "UNRECORDED_SALE",
      "WRONG_RECORD",
      "UNKNOWN",
      "OTHER",
    ]) {
      assert.equal(
        isCountSubmissionResult({
          countId: "c-1",
          sessionId: "s-1",
          productId: "p-1",
          sessionStatus: "COMPLETED",
          systemQuantity: 10,
          actualQuantity: 8,
          deltaQuantity: -2,
          reasonCode: reason,
          note: reason === "OTHER" ? "Khác" : null,
          adjustmentId: "a-1",
          adjustmentStatus: "PENDING",
          approvalBlockedReason: null,
          recountOfCountId: null,
          recountOfAdjustmentId: null,
          sourceIncidentId: null,
          countedAt: "2026-12-15T10:05:00Z",
          newlySubmitted: true,
        }),
        true,
        `Should accept backend reason code ${reason}`,
      );
    }

    // Legacy wrong enum MUST be rejected
    assert.equal(
      isCountSubmissionResult({
        countId: "c-1",
        sessionId: "s-1",
        productId: "p-1",
        sessionStatus: "COMPLETED",
        systemQuantity: 10,
        actualQuantity: 8,
        deltaQuantity: -2,
        reasonCode: "BREAKAGE",
        note: null,
        adjustmentId: "a-1",
        adjustmentStatus: "PENDING",
        approvalBlockedReason: null,
        recountOfCountId: null,
        recountOfAdjustmentId: null,
        sourceIncidentId: null,
        countedAt: "2026-12-15T10:05:00Z",
        newlySubmitted: true,
      }),
      false,
    );

    // Mismatch without adjustment AND without approvalBlockedReason MUST be rejected
    assert.equal(
      isCountSubmissionResult({
        countId: "c-1",
        sessionId: "s-1",
        productId: "p-1",
        sessionStatus: "COMPLETED",
        systemQuantity: 10,
        actualQuantity: 8,
        deltaQuantity: -2,
        reasonCode: "DAMAGED",
        note: null,
        adjustmentId: null,
        adjustmentStatus: null,
        approvalBlockedReason: null,
        recountOfCountId: null,
        recountOfAdjustmentId: null,
        sourceIncidentId: null,
        countedAt: "2026-12-15T10:05:00Z",
        newlySubmitted: true,
      }),
      false,
    );
  });

  it("D10-02: enforces per-status nullability for APPROVED, REJECTED, and WITHDRAWN adjustment decisions", () => {
    const base = {
      adjustmentId: "a-1",
      countId: "c-1",
      productId: "p-1",
      deltaQuantity: -2,
      replayed: false,
    };

    assert.equal(
      isAdjustmentDecisionResult(
        {
          ...base,
          status: "APPROVED",
          transactionId: "tx-1",
          onHandBefore: 10,
          onHandAfter: 8,
          reservedAfter: 1,
          decisionReason: null,
          withdrawReason: null,
          decidedAt: "2026-12-15T11:00:00Z",
          withdrawnAt: null,
        },
        "APPROVED",
        "a-1",
      ),
      true,
    );

    // APPROVED missing transactionId or null balances MUST fail
    assert.equal(
      isAdjustmentDecisionResult(
        {
          ...base,
          status: "APPROVED",
          transactionId: null,
          onHandBefore: 10,
          onHandAfter: 8,
          reservedAfter: 1,
          decisionReason: null,
          withdrawReason: null,
          decidedAt: "2026-12-15T11:00:00Z",
          withdrawnAt: null,
        },
        "APPROVED",
        "a-1",
      ),
      false,
    );

    // REJECTED with exact BE null ledger/balance fields MUST pass
    assert.equal(
      isAdjustmentDecisionResult(
        {
          ...base,
          status: "REJECTED",
          transactionId: null,
          onHandBefore: null,
          onHandAfter: null,
          reservedAfter: null,
          decisionReason: "Cần đếm lại",
          withdrawReason: null,
          decidedAt: "2026-12-15T11:00:00Z",
          withdrawnAt: null,
        },
        "REJECTED",
        "a-1",
      ),
      true,
    );

    // REJECTED missing decisionReason MUST fail
    assert.equal(
      isAdjustmentDecisionResult(
        {
          ...base,
          status: "REJECTED",
          transactionId: null,
          onHandBefore: null,
          onHandAfter: null,
          reservedAfter: null,
          decisionReason: "  ",
          withdrawReason: null,
          decidedAt: "2026-12-15T11:00:00Z",
          withdrawnAt: null,
        },
        "REJECTED",
        "a-1",
      ),
      false,
    );

    // WITHDRAWN with exact BE null ledger/balance fields MUST pass
    assert.equal(
      isAdjustmentDecisionResult(
        {
          ...base,
          status: "WITHDRAWN",
          transactionId: null,
          onHandBefore: null,
          onHandAfter: null,
          reservedAfter: null,
          decisionReason: null,
          withdrawReason: "Đếm sót 1 hộp",
          decidedAt: null,
          withdrawnAt: "2026-12-15T11:00:00Z",
        },
        "WITHDRAWN",
        "a-1",
      ),
      true,
    );

    // Wrong expected status or mismatched adjustmentId MUST fail
    assert.equal(
      isAdjustmentDecisionResult(
        {
          ...base,
          status: "REJECTED",
          transactionId: null,
          onHandBefore: null,
          onHandAfter: null,
          reservedAfter: null,
          decisionReason: "Lý do",
          withdrawReason: null,
          decidedAt: "2026-12-15T11:00:00Z",
          withdrawnAt: null,
        },
        "APPROVED",
        "a-1",
      ),
      false,
    );
  });

  it("D10-04: allows nullable catalog metadata and balance projections in session/adjustment history without opening blind privacy leaks", () => {
    assert.equal(
      isCountSessionHistoryView({
        sessionId: "s-1",
        productId: "p-1",
        sku: null,
        productName: null,
        unitCode: null,
        quantityScale: null,
        status: "COMPLETED",
        openedAt: "2026-12-15T10:00:00Z",
        expiresAt: "2026-12-15T10:15:00Z",
        extensionCount: 0,
        maxExtensions: 2,
        countedBy: "u-1",
        recountOfAdjustmentId: null,
        recountOfCountId: null,
        sourceIncidentId: null,
        closedAt: "2026-12-15T10:05:00Z",
        closedReason: null,
        closedBy: null,
        countId: "c-1",
        systemQuantity: 10,
        actualQuantity: 8,
        deltaQuantity: -2,
        reasonCode: "DAMAGED",
        note: null,
        countedAt: "2026-12-15T10:05:00Z",
        adjustmentId: "a-1",
        adjustmentStatus: "PENDING",
      }),
      true,
    );

    assert.equal(
      isAdjustmentHistoryView({
        adjustmentId: "a-1",
        countId: "c-1",
        sessionId: "s-1",
        productId: "p-1",
        sku: null,
        productName: null,
        unitCode: null,
        quantityScale: null,
        status: "PENDING",
        requestedBy: "u-staff",
        decidedBy: null,
        decisionReason: null,
        withdrawReason: null,
        approvedLedgerTxId: null,
        decidedAt: null,
        withdrawnAt: null,
        createdAt: "2026-12-15T10:05:00Z",
        isOverdue: false,
        pendingHours: 12,
        systemQuantity: 10,
        actualQuantity: 8,
        deltaQuantity: -2,
        reasonCode: "UNKNOWN",
        note: null,
        countedAt: "2026-12-15T10:05:00Z",
        recountOfAdjustmentId: null,
        recountOfCountId: null,
        sourceIncidentId: null,
        currentOnHand: null,
        currentReserved: null,
        projectedOnHand: null,
        canApprove: true,
        canWithdraw: false,
      }),
      true,
    );

    // Reject open session in history leaking systemQuantity
    assert.equal(
      isCountSessionHistoryView({
        sessionId: "s-1",
        productId: "p-1",
        sku: "SP000001",
        productName: "Nước lọc",
        unitCode: "chai",
        quantityScale: 0,
        status: "OPEN",
        openedAt: "2026-12-15T10:00:00Z",
        expiresAt: "2026-12-15T10:15:00Z",
        extensionCount: 0,
        maxExtensions: 2,
        countedBy: "u-1",
        recountOfAdjustmentId: null,
        recountOfCountId: null,
        sourceIncidentId: null,
        closedAt: null,
        closedReason: null,
        closedBy: null,
        countId: null,
        systemQuantity: 99,
        actualQuantity: null,
        deltaQuantity: null,
        reasonCode: null,
        note: null,
        countedAt: null,
        adjustmentId: null,
        adjustmentStatus: null,
      }),
      false,
    );
  });

  it("D10-01 recovery: preserves legacy uncertain SUBMIT_COUNT key/payload without mutating canonical payload", () => {
    const store = createInflightRecoveryStore({ storage: null });
    const ctx = {
      tenantId: "t-1",
      userId: "u-1",
      operationType: "SUBMIT_COUNT",
      resourceScopeId: "submit-sess-1",
    };
    const started = store.startSubmission(
      ctx,
      { sessionId: "sess-1", actualQuantity: 8, reasonCode: "BREAKAGE", note: null },
      "Gửi kiểm kê",
      createInitialSubmissionState(),
      "old-req-key-1",
    );
    store.saveState(ctx, onUncertainOrTransientError(started.state, "Timeout"));

    // Must remain locked with exact original key & canonical payload until lookup resolves
    const blocked = store.startSubmission(
      ctx,
      { sessionId: "sess-1", actualQuantity: 8, reasonCode: "DAMAGED", note: null },
      "Gửi kiểm kê",
    );
    assert.equal(blocked.started, false);
    assert.equal(blocked.state.requestKey, "old-req-key-1");
    assert.deepEqual(blocked.state.canonicalPayload, {
      sessionId: "sess-1",
      actualQuantity: 8,
      reasonCode: "BREAKAGE",
      note: null,
    });
  });

  it("supports fixed extend step key inside InflightRecoveryStore", () => {
    const store = createInflightRecoveryStore({ storage: null });
    const ctx = {
      tenantId: "t-1",
      userId: "u-1",
      operationType: "EXTEND_COUNT_SESSION",
      resourceScopeId: "extend-sess-1",
    };
    const started = store.startSubmission(
      ctx,
      { sessionId: "sess-1" },
      "Gia hạn phiên kiểm kê",
      createInitialSubmissionState(),
      buildExtendRequestKey("sess-1", 0),
    );
    assert.equal(started.started, true);
    assert.equal(started.state.requestKey, "extend-sess-1-1");
    store.saveState(ctx, onUncertainOrTransientError(started.state, "Timeout"));
    const blockedSecond = store.startSubmission(
      ctx,
      { sessionId: "sess-1" },
      "Gia hạn phiên kiểm kê",
      undefined,
      buildExtendRequestKey("sess-1", 0),
    );
    assert.equal(blockedSecond.started, false);
    assert.equal(blockedSecond.state.requestKey, "extend-sess-1-1");
  });

  it("D11-04: rejects contradictory count submissions, arbitrary blocked reasons, bad product/actual match, and >35m session", () => {
    const validSub = {
      countId: "c-1",
      sessionId: "s-1",
      productId: "p-1",
      sessionStatus: "COMPLETED",
      systemQuantity: 10,
      actualQuantity: 8,
      deltaQuantity: -2,
      reasonCode: "DAMAGED",
      note: null,
      adjustmentId: "a-1",
      adjustmentStatus: "PENDING",
      approvalBlockedReason: null,
      recountOfCountId: null,
      recountOfAdjustmentId: null,
      sourceIncidentId: null,
      countedAt: "2026-12-15T10:05:00Z",
      newlySubmitted: true,
    };

    // Gap 1: delta != 0 with reasonCode = null MUST be rejected
    assert.equal(isCountSubmissionResult({ ...validSub, reasonCode: null }), false);
    // Gap 2: OTHER with blank/null note MUST be rejected
    assert.equal(isCountSubmissionResult({ ...validSub, reasonCode: "OTHER", note: "   " }), false);
    // Gap 3: adjustmentId = null with arbitrary approvalBlockedReason MUST be rejected
    assert.equal(
      isCountSubmissionResult({
        ...validSub,
        adjustmentId: null,
        adjustmentStatus: null,
        approvalBlockedReason: "arbitrary",
      }),
      false,
    );
    // Only official blocked reasons allowed when delta != 0 and adjustmentId = null
    for (const allowedReason of ["NO_OTHER_OWNER_APPROVER", "APPROVER_VERIFICATION_UNAVAILABLE"]) {
      assert.equal(
        isCountSubmissionResult({
          ...validSub,
          adjustmentId: null,
          adjustmentStatus: null,
          approvalBlockedReason: allowedReason,
        }),
        true,
      );
    }
    // Zero delta MUST have null reason, note, adjustment, blockedReason
    const zeroBase = {
      ...validSub,
      actualQuantity: 10,
      deltaQuantity: 0,
      reasonCode: null,
      note: null,
      adjustmentId: null,
      adjustmentStatus: null,
      approvalBlockedReason: null,
    };
    assert.equal(isCountSubmissionResult(zeroBase), true);
    assert.equal(isCountSubmissionResult({ ...zeroBase, reasonCode: "DAMAGED" }), false);
    assert.equal(
      isCountSubmissionResult({ ...zeroBase, approvalBlockedReason: "NO_OTHER_OWNER_APPROVER" }),
      false,
    );
    // Decimal kg/lit tolerance without float error: 1.000 - 0.667 = 0.333 -> actual=0.667 -> delta=-0.333
    assert.equal(
      isCountSubmissionResult({
        ...validSub,
        systemQuantity: 1,
        actualQuantity: 0.667,
        deltaQuantity: -0.333,
      }, { sessionId: "s-1", productId: "p-1", actualQuantity: 0.667 }),
      true,
    );
    // Wrong productId or actualQuantity MUST be rejected
    assert.equal(
      isCountSubmissionResult(validSub, { sessionId: "s-1", productId: "p-other", actualQuantity: 8 }),
      false,
    );
    assert.equal(
      isCountSubmissionResult(validSub, { sessionId: "s-1", productId: "p-1", actualQuantity: 9 }),
      false,
    );

    // CountSessionView > 35m or extensionCount > 2 MUST be rejected
    assert.equal(
      isCountSessionView({
        sessionId: "s-1",
        productId: "p-1",
        status: "OPEN",
        openedAt: "2026-12-15T10:00:00Z",
        expiresAt: "2026-12-15T10:36:00Z",
        extensionCount: 2,
        maxExtensions: 2,
        recountOfAdjustmentId: null,
        recountOfCountId: null,
        sourceIncidentId: null,
        resumedExisting: false,
      }),
      false,
    );
  });
});
