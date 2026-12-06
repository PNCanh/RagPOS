import { api } from "@/lib/api";
import type { PageResult } from "@/types/inventory";
import type { ReturnLine, ReturnRequest, ReturnStatus } from "@/types/return";

export const returnApi = {
  list: (params: { orderId?: string; status?: ReturnStatus | ""; page?: number; size?: number } = {}) => {
    const search = new URLSearchParams();
    for (const [key, value] of Object.entries(params)) {
      if (value !== undefined && value !== null && value !== "") search.set(key, String(value));
    }
    const text = search.toString();
    return api.get<PageResult<ReturnRequest>>(`/api/returns${text ? `?${text}` : ""}`);
  },
  get: (returnId: string) => api.get<ReturnRequest>(`/api/returns/${returnId}`),
  create: (orderId: string, reason: string, items: ReturnLine[]) =>
    api.post<ReturnRequest>("/api/returns", { orderId, reason, items }),
  /** Omit items to approve exactly what was requested. */
  approve: (returnId: string, items?: ReturnLine[], note?: string) =>
    api.post<ReturnRequest>(`/api/returns/${returnId}/approve`, { items, note }),
  reject: (returnId: string, reason: string) => api.post<ReturnRequest>(`/api/returns/${returnId}/reject`, { reason }),
};
