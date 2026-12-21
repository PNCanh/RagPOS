import { apiFetch } from "@/lib/api-client";
import {
  isActiveSessionResponse,
  isAdjustmentDecisionResult,
  isAdjustmentHistoryView,
  isCountPreviewResult,
  isCountSessionHistoryView,
  isCountSessionView,
  isCountSubmissionResult,
  isPagedAdjustmentsView,
  isPagedSessionsView,
} from "@/lib/response-validators";
import type {
  ActiveSessionResponse,
  AdjustmentDecisionResult,
  AdjustmentHistoryView,
  AdjustmentStatus,
  CountPreviewResult,
  CountSessionHistoryView,
  CountSessionStatus,
  CountSessionView,
  CountSubmissionResult,
  DiscrepancyReasonCode,
  PagedAdjustmentsView,
  PagedSessionsView,
} from "@/types/product-inventory";

export async function getActiveCountSession(): Promise<ActiveSessionResponse> {
  return apiFetch<ActiveSessionResponse>("/api/inventory/counts/sessions/active", {
    validateResponse: isActiveSessionResponse,
  });
}

export async function openCountSession(
  payload: {
    productId: string;
    recountOfAdjustmentId?: string | null;
    sourceIncidentId?: string | null;
  },
  idempotencyKey: string,
): Promise<CountSessionView> {
  return apiFetch<CountSessionView>("/api/inventory/counts/sessions", {
    method: "POST",
    idempotencyKey,
    body: payload,
    validateResponse: (v): v is CountSessionView =>
      isCountSessionView(v, { productId: payload.productId, status: "OPEN" }),
  });
}

function parseExtendStepFromKey(key: string): number | undefined {
  const m = key.match(/(?:-|:step:)(1|2)$/);
  return m ? Number(m[1]) : undefined;
}

export async function extendCountSession(
  sessionId: string,
  idempotencyKey: string,
  expectedExtensionCount?: number,
): Promise<CountSessionView> {
  const expectedStep = expectedExtensionCount ?? parseExtendStepFromKey(idempotencyKey);
  return apiFetch<CountSessionView>(
    `/api/inventory/counts/sessions/${encodeURIComponent(sessionId)}/extend`,
    {
      method: "POST",
      idempotencyKey,
      validateResponse: (v): v is CountSessionView =>
        isCountSessionView(v, {
          sessionId,
          status: "OPEN",
          ...(expectedStep !== undefined ? { extensionCount: expectedStep } : { minExtensionCount: 1 }),
        }),
    },
  );
}

export async function cancelCountSession(
  sessionId: string,
  reason: string | null,
  idempotencyKey: string,
): Promise<CountSessionView> {
  return apiFetch<CountSessionView>(
    `/api/inventory/counts/sessions/${encodeURIComponent(sessionId)}/cancel`,
    {
      method: "POST",
      idempotencyKey,
      body: { reason: reason?.trim() ? reason.trim() : null },
      validateResponse: (v): v is CountSessionView =>
        isCountSessionView(v, { sessionId, status: "CANCELLED" }),
    },
  );
}

export async function previewCountSession(
  sessionId: string,
  actualQuantity: number,
  signal?: AbortSignal,
): Promise<CountPreviewResult> {
  return apiFetch<CountPreviewResult>(
    `/api/inventory/counts/sessions/${encodeURIComponent(sessionId)}/preview`,
    {
      method: "POST",
      body: { actualQuantity },
      signal,
      validateResponse: (v): v is CountPreviewResult => isCountPreviewResult(v, actualQuantity),
    },
  );
}

export async function submitCountSession(
  sessionId: string,
  payload: {
    actualQuantity: number;
    reasonCode?: DiscrepancyReasonCode | null;
    note?: string | null;
  },
  idempotencyKey: string,
  options?: { expectedProductId?: string },
): Promise<CountSubmissionResult> {
  return apiFetch<CountSubmissionResult>(
    `/api/inventory/counts/sessions/${encodeURIComponent(sessionId)}/submit`,
    {
      method: "POST",
      idempotencyKey,
      body: payload,
      validateResponse: (v): v is CountSubmissionResult =>
        isCountSubmissionResult(v, {
          sessionId,
          productId: options?.expectedProductId,
          actualQuantity: payload.actualQuantity,
        }),
    },
  );
}

export async function listCountSessions({
  productId,
  status,
  page = 0,
  size = 20,
}: {
  productId?: string;
  status?: CountSessionStatus | "";
  page?: number;
  size?: number;
} = {}): Promise<PagedSessionsView> {
  const params = new URLSearchParams();
  if (productId) params.set("productId", productId);
  if (status) params.set("status", status);
  params.set("page", String(page));
  params.set("size", String(size));
  return apiFetch<PagedSessionsView>(`/api/inventory/counts/sessions?${params.toString()}`, {
    validateResponse: isPagedSessionsView,
  });
}

export async function getCountSessionDetail(sessionId: string): Promise<CountSessionHistoryView> {
  return apiFetch<CountSessionHistoryView>(
    `/api/inventory/counts/sessions/${encodeURIComponent(sessionId)}`,
    {
      validateResponse: (v): v is CountSessionHistoryView =>
        isCountSessionHistoryView(v) && v.sessionId === sessionId,
    },
  );
}

export async function listAdjustments({
  status,
  productId,
  page = 0,
  size = 20,
}: {
  status?: AdjustmentStatus | "";
  productId?: string;
  page?: number;
  size?: number;
} = {}): Promise<PagedAdjustmentsView> {
  const params = new URLSearchParams();
  if (status) params.set("status", status);
  if (productId) params.set("productId", productId);
  params.set("page", String(page));
  params.set("size", String(size));
  return apiFetch<PagedAdjustmentsView>(`/api/inventory/adjustments?${params.toString()}`, {
    validateResponse: isPagedAdjustmentsView,
  });
}

export async function getAdjustmentDetail(adjustmentId: string): Promise<AdjustmentHistoryView> {
  return apiFetch<AdjustmentHistoryView>(
    `/api/inventory/adjustments/${encodeURIComponent(adjustmentId)}`,
    {
      validateResponse: (v): v is AdjustmentHistoryView =>
        isAdjustmentHistoryView(v) && v.adjustmentId === adjustmentId,
    },
  );
}

export async function approveAdjustment(
  adjustmentId: string,
  idempotencyKey: string,
): Promise<AdjustmentDecisionResult> {
  return apiFetch<AdjustmentDecisionResult>(
    `/api/inventory/adjustments/${encodeURIComponent(adjustmentId)}/approve`,
    {
      method: "POST",
      idempotencyKey,
      validateResponse: (v): v is AdjustmentDecisionResult =>
        isAdjustmentDecisionResult(v, "APPROVED", adjustmentId),
    },
  );
}

export async function rejectAdjustment(
  adjustmentId: string,
  decisionReason: string,
  idempotencyKey: string,
): Promise<AdjustmentDecisionResult> {
  return apiFetch<AdjustmentDecisionResult>(
    `/api/inventory/adjustments/${encodeURIComponent(adjustmentId)}/reject`,
    {
      method: "POST",
      idempotencyKey,
      body: { decisionReason: decisionReason.trim() },
      validateResponse: (v): v is AdjustmentDecisionResult =>
        isAdjustmentDecisionResult(v, "REJECTED", adjustmentId),
    },
  );
}

export async function withdrawAdjustment(
  adjustmentId: string,
  withdrawReason: string,
  idempotencyKey: string,
): Promise<AdjustmentDecisionResult> {
  return apiFetch<AdjustmentDecisionResult>(
    `/api/inventory/adjustments/${encodeURIComponent(adjustmentId)}/withdraw`,
    {
      method: "POST",
      idempotencyKey,
      body: { withdrawReason: withdrawReason.trim() },
      validateResponse: (v): v is AdjustmentDecisionResult =>
        isAdjustmentDecisionResult(v, "WITHDRAWN", adjustmentId),
    },
  );
}
