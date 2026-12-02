import { api } from "@/lib/api";
import type {
  Balance,
  BalanceSummary,
  MovementType,
  PageResult,
  ReservationHistory,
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
  reservationHistory: (params: { productId?: string; from?: string; to?: string; page?: number; size?: number }) =>
    api.get<PageResult<ReservationHistory>>(`/api/inventory/reservations/history${query(params)}`),
};
