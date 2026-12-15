import fs from "node:fs";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { ApiError } from "@/lib/api-client";
import { lookupInventoryOperation } from "@/features/inventory/api";
import {
  approveAdjustment,
  cancelCountSession,
  extendCountSession,
  getActiveCountSession,
  getAdjustmentDetail,
  getCountSessionDetail,
  listAdjustments,
  listCountSessions,
  openCountSession,
  previewCountSession,
  rejectAdjustment,
  submitCountSession,
  withdrawAdjustment,
} from "@/features/inventory/count-api";
import { mapStockCountErrorMessage } from "@/features/inventory/count-helpers";

type ContractFixture = {
  ids: {
    tenantId: string;
    ownerId: string;
    staffId: string;
    productId: string;
    legacyProductId: string;
    sessionId: string;
    legacySessionId: string;
    countId: string;
    zeroCountId: string;
    legacyCountId: string;
    adjustmentId: string;
    legacyAdjustmentId: string;
    txId: string;
  };
  responses: {
    openSession: unknown;
    activeSession: unknown;
    activeSessionEmpty: unknown;
    extendSession: unknown;
    cancelSession: unknown;
    previewCount: unknown;
    submitWithDelta: unknown;
    submitZeroDelta: unknown;
    listSessions: unknown;
    sessionDetail: unknown;
    listAdjustments: unknown;
    adjustmentDetail: unknown;
    approveAdjustment: unknown;
    rejectAdjustment: unknown;
    withdrawAdjustment: unknown;
    operationLookup: unknown;
  };
  errors: {
    sessionExpired: { status: number; body: unknown };
    adjustmentBelowReserved: { status: number; body: unknown };
    invalidReasonCode: { status: number; body: unknown };
  };
};

const fixturePath = path.resolve(__dirname, "fixtures", "stock-count-contract.json");
const contract = JSON.parse(fs.readFileSync(fixturePath, "utf-8")) as ContractFixture;

const originalFetch = globalThis.fetch;

afterEach(() => {
  globalThis.fetch = originalFetch;
});

function mockJsonResponse(body: unknown, status = 200): typeof globalThis.fetch {
  return async () =>
    new Response(JSON.stringify(body), {
      status,
      headers: { "Content-Type": "application/json" },
    });
}

describe("BE->FE real Jackson contract for Plan 04/05 Stock Count & Adjustments (D10-08)", () => {
  it("parses and validates every endpoint response serialized by Spring StockCountController & StockAdjustmentController", async () => {
    const { ids, responses } = contract;

    globalThis.fetch = mockJsonResponse(responses.openSession, 201);
    const opened = await openCountSession({ productId: ids.productId }, "k-open");
    expect(opened.sessionId).toBe(ids.sessionId);
    expect("cutoffOnHand" in opened).toBe(false);

    globalThis.fetch = mockJsonResponse(responses.activeSession);
    const active = await getActiveCountSession();
    expect(active.activeSession?.sessionId).toBe(ids.sessionId);

    globalThis.fetch = mockJsonResponse(responses.activeSessionEmpty);
    const emptyActive = await getActiveCountSession();
    expect(emptyActive.activeSession).toBeNull();

    globalThis.fetch = mockJsonResponse(responses.extendSession);
    const extended = await extendCountSession(ids.sessionId, "k-ext");
    expect(extended.extensionCount).toBe(1);

    globalThis.fetch = mockJsonResponse(responses.cancelSession);
    const cancelled = await cancelCountSession(ids.sessionId, "Hủy ca kiểm kê", "k-can");
    expect(cancelled.status).toBe("CANCELLED");

    globalThis.fetch = mockJsonResponse(responses.previewCount);
    const preview = await previewCountSession(ids.sessionId, 8);
    expect(preview.cutoffSystemQuantity).toBe(10);
    expect(preview.deltaQuantity).toBe(-2);
    expect(preview.reasonRequired).toBe(true);

    globalThis.fetch = mockJsonResponse(responses.submitWithDelta, 201);
    const submittedDelta = await submitCountSession(
      ids.sessionId,
      { actualQuantity: 8, reasonCode: "DAMAGED", note: "Vỡ chai" },
      "k-sub-1",
    );
    expect(submittedDelta.adjustmentId).toBe(ids.adjustmentId);
    expect(submittedDelta.adjustmentStatus).toBe("PENDING");
    expect(submittedDelta.reasonCode).toBe("DAMAGED");

    globalThis.fetch = mockJsonResponse(responses.submitZeroDelta, 201);
    const submittedZero = await submitCountSession(
      ids.sessionId,
      { actualQuantity: 10, reasonCode: null, note: null },
      "k-sub-0",
    );
    expect(submittedZero.deltaQuantity).toBe(0);
    expect(submittedZero.adjustmentId).toBeNull();

    globalThis.fetch = mockJsonResponse(responses.listSessions);
    const sessionsPage = await listCountSessions({ page: 0, size: 20 });
    expect(sessionsPage.items).toHaveLength(2);
    expect(sessionsPage.items[0].status).toBe("OPEN");
    expect(sessionsPage.items[0].systemQuantity).toBeNull();
    expect(sessionsPage.items[1].status).toBe("COMPLETED");
    expect(sessionsPage.items[1].sku).toBeNull();
    expect(sessionsPage.items[1].quantityScale).toBeNull();

    globalThis.fetch = mockJsonResponse(responses.sessionDetail);
    const sessionDetail = await getCountSessionDetail(ids.legacySessionId);
    expect(sessionDetail.sessionId).toBe(ids.legacySessionId);
    expect(sessionDetail.adjustmentStatus).toBe("PENDING");

    globalThis.fetch = mockJsonResponse(responses.listAdjustments);
    const adjustmentsPage = await listAdjustments({ page: 0, size: 20 });
    expect(adjustmentsPage.items).toHaveLength(2);
    expect(adjustmentsPage.items[0].isOverdue).toBe(true);
    expect(adjustmentsPage.items[0].canApprove).toBe(true);
    expect(adjustmentsPage.items[1].sku).toBeNull();
    expect(adjustmentsPage.items[1].currentOnHand).toBeNull();
    expect(adjustmentsPage.items[1].projectedOnHand).toBeNull();

    globalThis.fetch = mockJsonResponse(responses.adjustmentDetail);
    const adjustmentDetail = await getAdjustmentDetail(ids.adjustmentId);
    expect(adjustmentDetail.adjustmentId).toBe(ids.adjustmentId);
    expect(adjustmentDetail.projectedOnHand).toBe(7);

    globalThis.fetch = mockJsonResponse(responses.approveAdjustment);
    const approved = await approveAdjustment(ids.adjustmentId, "k-app");
    expect(approved.status).toBe("APPROVED");
    expect(approved.transactionId).toBe(ids.txId);
    expect(approved.onHandAfter).toBe(7);

    globalThis.fetch = mockJsonResponse(responses.rejectAdjustment);
    const rejected = await rejectAdjustment(ids.adjustmentId, "Số liệu chưa khớp", "k-rej");
    expect(rejected.status).toBe("REJECTED");
    expect(rejected.transactionId).toBeNull();
    expect(rejected.onHandAfter).toBeNull();

    globalThis.fetch = mockJsonResponse(responses.withdrawAdjustment);
    const withdrawn = await withdrawAdjustment(ids.adjustmentId, "Đếm lại nhầm lô", "k-wd");
    expect(withdrawn.status).toBe("WITHDRAWN");
    expect(withdrawn.transactionId).toBeNull();
    expect(withdrawn.withdrawReason).toBe("Đếm lại nhầm lô");

    globalThis.fetch = mockJsonResponse(responses.operationLookup);
    const opStatus = await lookupInventoryOperation("SUBMIT_COUNT", "k-sub-1");
    expect(opStatus.status).toBe("SUCCEEDED");
    expect(opStatus.resourceId).toBe(ids.countId);
  });

  it("maps real GlobalExceptionHandler & controller error payloads through apiFetch + mapCountErrorMessage", async () => {
    const { errors } = contract;

    for (const [errEntry, expectedCode, expectedSnippet] of [
      [errors.sessionExpired, "SESSION_EXPIRED", "hết hạn"],
      [errors.adjustmentBelowReserved, "ADJUSTMENT_BELOW_RESERVED", "s' < r"],
      [errors.invalidReasonCode, "INVALID_REASON_CODE", "lý do"],
    ] as const) {
      globalThis.fetch = mockJsonResponse(errEntry.body, errEntry.status);
      try {
        await submitCountSession(contract.ids.sessionId, { actualQuantity: 8, reasonCode: "DAMAGED" }, "k-err");
        throw new Error(`Expected ApiError for ${expectedCode}`);
      } catch (err) {
        expect(err).toBeInstanceOf(ApiError);
        const apiErr = err as ApiError;
        expect(apiErr.code).toBe(expectedCode);
        expect(apiErr.rejectionClass).toBe("DEFINITIVE_BUSINESS_REJECTION");
        expect(mapStockCountErrorMessage(apiErr.code, apiErr.message).toLowerCase()).toContain(expectedSnippet);
      }
    }
  });
});
