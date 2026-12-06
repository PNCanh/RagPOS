import { api, newIdempotencyKey } from "@/lib/api";
import type { PageResult } from "@/types/inventory";
import type { DiscountPolicy, DiscountType, Order, OrderStatus } from "@/types/order";

export const orderApi = {
  list: (params: { status?: OrderStatus; page?: number; size?: number } = {}) => {
    const search = new URLSearchParams();
    if (params.status) search.set("status", params.status);
    if (params.page !== undefined) search.set("page", String(params.page));
    if (params.size !== undefined) search.set("size", String(params.size));
    const text = search.toString();
    return api.get<PageResult<Order>>(`/api/orders${text ? `?${text}` : ""}`);
  },
  get: (orderId: string) => api.get<Order>(`/api/orders/${orderId}`),
  createDraft: () => api.post<Order>("/api/orders", undefined, { idempotencyKey: newIdempotencyKey() }),
  addItem: (orderId: string, productId: string, quantity: number) =>
    api.post<Order>(`/api/orders/${orderId}/items`, { productId, quantity }),
  updateItem: (orderId: string, orderItemId: string, quantity: number) =>
    api.put<Order>(`/api/orders/${orderId}/items/${orderItemId}`, { quantity }),
  removeItem: (orderId: string, orderItemId: string) =>
    api.delete<Order>(`/api/orders/${orderId}/items/${orderItemId}`),
  applyDiscount: (orderId: string, type: DiscountType, value: number) =>
    api.put<Order>(`/api/orders/${orderId}/discount`, { type, value }),
  confirm: (orderId: string, expectedTotal: number) => api.post<Order>(`/api/orders/${orderId}/confirm`, { expectedTotal }),
  reopen: (orderId: string) => api.post<Order>(`/api/orders/${orderId}/reopen`),
  setCustomer: (orderId: string, customerId: string | null) =>
    api.put<Order>(`/api/orders/${orderId}/customer`, { customerId }),
};

export const discountPolicyApi = {
  get: () => api.get<DiscountPolicy>("/api/discounts/policy"),
  set: (maxPercent: number, maxAmount: number | null) =>
    api.put<DiscountPolicy>("/api/discounts/policy", { maxPercent, maxAmount }),
};
