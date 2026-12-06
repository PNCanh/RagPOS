import { api } from "@/lib/api";
import type {
  AdjustmentStatus,
  Balance,
  BalanceSummary,
  MovementType,
  PageResult,
  ReservationHistory,
  ReceiptLine,
  ReturnReceipt,
  StockAdjustment,
  StockAdjustmentResult,
  StockCount,
  StockMovementResult,
  StockTransaction,
} from "@/types/inventory";

function query(params: Record<string, string | number | boolean | undefined | null>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && value !== "") search.set(key, String(value));
  }
  const text = search.toString();
  return text ? `?${text}` : "";
}

export const inventoryApi = {
  summary: () => api.get<BalanceSummary>("/api/inventory/balances/summary"),
  balances: (params: { page?: number; size?: number; lowStock?: boolean }) =>
    api.get<PageResult<Balance>>(`/api/inventory/balances${query(params)}`),
  balance: (productId: string) => api.get<Balance>(`/api/inventory/balances/${productId}`),
  setMinimum: (productId: string, minimumQuantity: number | null) =>
    api.put<Balance>(`/api/inventory/balances/${productId}/minimum`, { minimumQuantity }),
  transactions: (params: {
    productId?: string;
    type?: MovementType | "";
    from?: string;
    to?: string;
    page?: number;
    size?: number;
  }) => api.get<PageResult<StockTransaction>>(`/api/inventory/transactions${query(params)}`),
  /** `idempotencyKey` must stay the same when the same movement is retried. */
  stockIn: (body: { productId: string; quantity: number; reason?: string }, idempotencyKey: string) =>
    api.post<StockMovementResult>("/api/inventory/stock-in", body, { idempotencyKey }),
  stockOut: (body: { productId: string; quantity: number; reason: string }, idempotencyKey: string) =>
    api.post<StockMovementResult>("/api/inventory/stock-out", body, { idempotencyKey }),
  reservationHistory: (params: { productId?: string; from?: string; to?: string; page?: number; size?: number }) =>
    api.get<PageResult<ReservationHistory>>(`/api/inventory/reservations/history${query(params)}`),
  /** FR-INV10: a receipt is drafted, then confirmed; confirm books RETURN_IN and tells Sales. */
  returnReceipts: (params: { returnId?: string; page?: number; size?: number }) =>
    api.get<PageResult<ReturnReceipt>>(`/api/inventory/return-receipts${query(params)}`),
  createReturnReceipt: (returnId: string, items: ReceiptLine[], note?: string) =>
    api.post<ReturnReceipt>("/api/inventory/return-receipts", { returnId, items, note }),
  confirmReturnReceipt: (receiptId: string) => api.post<ReturnReceipt>(`/api/inventory/return-receipts/${receiptId}/confirm`),
  /** FR-INV04: a count stores S at its cutoff version and the counted quantity; S itself does not move. */
  counts: (params: { productId?: string; page?: number; size?: number }) =>
    api.get<PageResult<StockCount>>(`/api/inventory/counts${query(params)}`),
  createCount: (body: { productId: string; countedQuantity: number; note?: string }) =>
    api.post<StockCount>("/api/inventory/counts", body),
  /** FR-INV05: one PENDING request per product; `supersedesId` replaces the open one. Approval adds the delta to the current S. */
  adjustments: (params: { status?: AdjustmentStatus | ""; productId?: string; page?: number; size?: number }) =>
    api.get<PageResult<StockAdjustment>>(`/api/inventory/adjustments${query(params)}`),
  requestAdjustment: (body: { countId?: string; productId?: string; delta?: number; reason: string; supersedesId?: string }) =>
    api.post<StockAdjustment>("/api/inventory/adjustments", body),
  approveAdjustment: (adjustmentId: string, note?: string) =>
    api.post<StockAdjustmentResult>(`/api/inventory/adjustments/${adjustmentId}/approve`, { note }),
  rejectAdjustment: (adjustmentId: string, note: string) =>
    api.post<StockAdjustment>(`/api/inventory/adjustments/${adjustmentId}/reject`, { note }),
};
