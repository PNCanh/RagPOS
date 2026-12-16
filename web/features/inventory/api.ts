import { api } from "@/lib/api";
import { apiFetch } from "@/lib/api-client";
import {
  isAlertView,
  isBalanceListResponse,
  isCompensateResultFor,
  isInventoryBalanceView,
  isLedgerEntryView,
  isOperationStatusViewFor,
  isPagedLedgerView,
  isPollAlertsResponse,
  isVoucherResult,
} from "@/lib/response-validators";
import type {
  AlertView,
  BalanceListResponse,
  CompensateResult,
  InventoryBalanceView,
  InventoryOperationType,
  LedgerEntryView,
  OperationStatusView,
  PagedLedgerView,
  PollAlertsResponse,
  VoucherResult,
} from "@/types/product-inventory";
import type { ReceiptLine, ReturnReceipt } from "@/types/inventory";

export async function listBalances({
  q,
  underThreshold,
  includeZeroDiscontinued = false,
  page = 0,
  size = 20,
}: {
  q?: string;
  underThreshold?: boolean;
  includeZeroDiscontinued?: boolean;
  page?: number;
  size?: number;
}): Promise<BalanceListResponse> {
  const params = new URLSearchParams();
  if (q && q.trim()) params.set("q", q.trim());
  if (underThreshold !== undefined) params.set("underThreshold", String(underThreshold));
  if (includeZeroDiscontinued) params.set("includeZeroDiscontinued", "true");
  params.set("page", String(page));
  params.set("size", String(size));
  return apiFetch<BalanceListResponse>(`/api/inventory/balances?${params.toString()}`, {
    validateResponse: isBalanceListResponse,
  });
}

export async function getBalanceDetail(productId: string): Promise<InventoryBalanceView> {
  return apiFetch<InventoryBalanceView>(`/api/inventory/balances/${encodeURIComponent(productId)}`, {
    validateResponse: (v): v is InventoryBalanceView =>
      isInventoryBalanceView(v) && v.productId === productId,
  });
}

export async function scanInventoryBarcode(barcode: string): Promise<InventoryBalanceView> {
  const params = new URLSearchParams({ barcode: barcode.trim() });
  return apiFetch<InventoryBalanceView>(`/api/inventory/scan?${params.toString()}`, {
    validateResponse: isInventoryBalanceView,
  });
}

export async function updateBalanceThreshold(
  productId: string,
  minimumQuantity: number | null,
  idempotencyKey: string,
): Promise<InventoryBalanceView> {
  return apiFetch<InventoryBalanceView>(
    `/api/inventory/balances/${encodeURIComponent(productId)}/threshold`,
    {
      method: "PUT",
      idempotencyKey,
      body: { minimumQuantity },
      validateResponse: (v): v is InventoryBalanceView =>
        isInventoryBalanceView(v) && v.productId === productId,
    },
  );
}

export async function createStockInVoucher(
  payload: {
    reasonCode: string;
    reasonDetail?: string | null;
    sourceName?: string | null;
    note?: string | null;
    lines: { productId: string; quantity: number }[];
  },
  idempotencyKey: string,
): Promise<VoucherResult> {
  return apiFetch<VoucherResult>("/api/inventory/vouchers/stock-in", {
    method: "POST",
    idempotencyKey,
    body: payload,
    validateResponse: (v): v is VoucherResult => isVoucherResult("STOCK_IN", v),
  });
}

export async function createStockOutVoucher(
  payload: {
    reasonCode: string;
    reasonDetail?: string | null;
    note?: string | null;
    lines: { productId: string; quantity: number }[];
  },
  idempotencyKey: string,
): Promise<VoucherResult> {
  return apiFetch<VoucherResult>("/api/inventory/vouchers/stock-out", {
    method: "POST",
    idempotencyKey,
    body: payload,
    validateResponse: (v): v is VoucherResult => isVoucherResult("STOCK_OUT", v),
  });
}

export async function searchStockLedger({
  productId,
  movementType,
  voucherCode,
  actorUserId,
  orderId,
  from,
  to,
  page = 0,
  size = 20,
}: {
  productId?: string;
  movementType?: string;
  voucherCode?: string;
  actorUserId?: string;
  orderId?: string;
  from?: string;
  to?: string;
  page?: number;
  size?: number;
}): Promise<PagedLedgerView> {
  const params = new URLSearchParams();
  if (productId) params.set("productId", productId);
  if (movementType) params.set("movementType", movementType);
  if (voucherCode && voucherCode.trim()) params.set("voucherCode", voucherCode.trim());
  if (actorUserId && actorUserId.trim()) params.set("actorUserId", actorUserId.trim());
  if (orderId && orderId.trim()) params.set("orderId", orderId.trim());
  if (from) params.set("from", from);
  if (to) params.set("to", to);
  params.set("page", String(page));
  params.set("size", String(size));
  return apiFetch<PagedLedgerView>(`/api/inventory/ledger/stock?${params.toString()}`, {
    validateResponse: isPagedLedgerView,
  });
}

export async function getLedgerTransactionDetail(transactionId: string): Promise<LedgerEntryView> {
  return apiFetch<LedgerEntryView>(
    `/api/inventory/ledger/stock/${encodeURIComponent(transactionId)}`,
    {
      validateResponse: (v): v is LedgerEntryView =>
        isLedgerEntryView(v) && v.transactionId === transactionId,
    },
  );
}

export async function compensateTransaction(
  transactionId: string,
  payload: { quantity: number; reasonCode: string; reasonDetail: string },
  idempotencyKey: string,
): Promise<CompensateResult> {
  return apiFetch<CompensateResult>(
    `/api/inventory/transactions/${encodeURIComponent(transactionId)}/compensate`,
    {
      method: "POST",
      idempotencyKey,
      body: payload,
      validateResponse: (v): v is CompensateResult => isCompensateResultFor(transactionId, v),
    },
  );
}

export async function pollOwnerAlerts({
  unacknowledgedOnly = true,
  page = 0,
  size = 20,
}: {
  unacknowledgedOnly?: boolean;
  page?: number;
  size?: number;
} = {}): Promise<PollAlertsResponse> {
  const params = new URLSearchParams({
    unacknowledgedOnly: String(unacknowledgedOnly),
    page: String(page),
    size: String(size),
  });
  return apiFetch<PollAlertsResponse>(`/api/inventory/alerts?${params.toString()}`, {
    validateResponse: isPollAlertsResponse,
  });
}

export async function acknowledgeOwnerAlert(alertId: string): Promise<AlertView> {
  return apiFetch<AlertView>(`/api/inventory/alerts/${encodeURIComponent(alertId)}/acknowledge`, {
    method: "POST",
    validateResponse: (v): v is AlertView => isAlertView(v) && v.alertId === alertId,
  });
}

export async function lookupInventoryOperation(
  operationType: InventoryOperationType | string,
  requestKey: string,
  expectedResourceId?: string | null,
): Promise<OperationStatusView> {
  return apiFetch<OperationStatusView>(
    `/api/inventory/operations/${encodeURIComponent(operationType)}/${encodeURIComponent(requestKey)}`,
    {
      validateResponse: (v): v is OperationStatusView =>
        isOperationStatusViewFor(operationType, requestKey, v, expectedResourceId),
    },
  );
}

// --- Return receipts used by the returns screen (lib/api.ts client).
export const inventoryApi = {
  /** One call books RETURN_IN for the sellable part; the receipt comes back CONFIRMED. Idempotency-Key is required. */
  createReturnReceipt: (returnId: string, lines: ReceiptLine[], note: string | undefined, idempotencyKey: string) =>
    api.post<ReturnReceipt>("/api/inventory/return-receipts", { returnId, note, lines }, { idempotencyKey }),
  /** Returns a plain List (not a page). */
  listReturnReceipts: (returnId?: string) =>
    api.get<ReturnReceipt[]>(`/api/inventory/return-receipts${returnId ? `?returnId=${returnId}` : ""}`),
};
