import { api } from "@/lib/api";
import type { Order, OrderPage, OrderSearchParams } from "@/types/order";

export const orderApi = {
  /** `GET /api/orders`: summaries without lines. */
  list: (params: OrderSearchParams = {}) => {
    const search = new URLSearchParams();
    for (const [key, value] of Object.entries(params)) {
      if (value !== undefined && value !== null && value !== "") search.set(key, String(value));
    }
    const text = search.toString();
    return api.get<OrderPage>(`/api/orders${text ? `?${text}` : ""}`);
  },
  /** `GET /api/orders/{id}`: the order with its lines. */
  get: (orderId: string) => api.get<Order>(`/api/orders/${orderId}`),
};
export type ProductMatch = {
  productId: string;
  sku: string;
  productName: string;
  unitCode: string;
  sellingPrice: number;
};

export type Receipt = {
  paymentId: string;
  completedAt: string;
  cashReceived: number | null;
  cashChange: number | null;
};

export type PaymentStatus = {
  orderStatus: Order["status"];
  paymentId: string | null;
  status: "NONE" | "PENDING" | "SUCCEEDED" | "FAILED" | "EXPIRED";
  qrPayload: string | null;
  expiresAt: string | null;
};

export type CountStatus = {
  productId: string;
  isBeingCounted: boolean;
  countSessionExpiresAt: string | null;
  hasPendingNegativeAdjustment: boolean;
};

export const pos = {
  counts: (productIds: string[]) =>
    api.post<CountStatus[]>("/api/orders/products/count-status", { productIds }),
  create: (idempotencyKey: string) =>
    api.post<{ orderId: string }>("/api/orders", undefined, { idempotencyKey }),
  products: (q: string) =>
    api.get<ProductMatch[]>(`/api/orders/products?q=${encodeURIComponent(q)}`),
  add: (id: string, productId: string) =>
    api.post<void>(`/api/orders/${id}/items`, { productId, quantity: 1 }),
  quantity: (id: string, productId: string, quantity: number) =>
    api.patch<void>(`/api/orders/${id}/items/${productId}`, { quantity }),
  remove: (id: string, productId: string) =>
    api.delete<void>(`/api/orders/${id}/items/${productId}`),
  discount: (id: string, productId: string, amount: number) =>
    api.put<void>(`/api/orders/${id}/items/${productId}/discount`, { amount }),
  customer: (id: string) => api.get<{ customerId: string | null }>(`/api/orders/${id}/customer`),
  link: (id: string, customerId: string | null) =>
    api.put(`/api/orders/${id}/customer`, { customerId }),
  confirm: (id: string) => api.post<void>(`/api/orders/${id}/confirm`),
  revise: (id: string) => api.post<{ orderId: string }>(`/api/orders/${id}/revise`),
  cancel: (id: string, reason: string) => api.post<void>(`/api/orders/${id}/cancel`, { reason }),
  cash: (id: string, cashReceived: number, idempotencyKey: string) =>
    api.post<void>(`/api/orders/${id}/payments/cash`, { cashReceived }, { idempotencyKey }),
  recover: (id: string) => api.post<void>(`/api/orders/${id}/payments/cash/recover`),
  qr: (id: string, idempotencyKey: string) =>
    api.post(`/api/orders/${id}/payments/qr`, undefined, { idempotencyKey }),
  cancelQr: (id: string) => api.post(`/api/orders/${id}/payments/qr/cancel`),
  simulate: (paymentId: string) => api.post(`/api/payments/${paymentId}/mock/confirm`),
  status: (id: string) => api.get<PaymentStatus>(`/api/orders/${id}/payment-status`),
  receipt: (id: string) => api.get<Receipt>(`/api/orders/${id}/receipt`),
};
