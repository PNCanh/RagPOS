import { api } from "@/lib/api";
import type { DiscountType, Order, OrderPage, OrderSearchParams } from "@/types/order";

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
export type PaymentMethod = "CASH" | "TRANSFER";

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

export const pos = {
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
  orderDiscount: (id: string, type: DiscountType, value: number) =>
    api.put<void>(`/api/orders/${id}/discount`, { type, value }),
  clearOrderDiscount: (id: string) => api.delete<void>(`/api/orders/${id}/discount`),
  customer: (id: string) => api.get<{ customerId: string | null }>(`/api/orders/${id}/customer`),
  link: (id: string, customerId: string | null) =>
    api.put(`/api/orders/${id}/customer`, { customerId }),
  confirm: (id: string) => api.post<void>(`/api/orders/${id}/confirm`),
  cancel: (id: string, reason: string) => api.post<void>(`/api/orders/${id}/cancel`, { reason }),
  /** Cash or a bank transfer the cashier saw arrive; a transfer is always the order total. */
  pay: (id: string, method: PaymentMethod, cashReceived: number, idempotencyKey: string) =>
    api.post<void>(`/api/orders/${id}/payments/cash`, { method, cashReceived }, { idempotencyKey }),
  recover: (id: string) => api.post<void>(`/api/orders/${id}/payments/cash/recover`),
  status: (id: string) => api.get<PaymentStatus>(`/api/orders/${id}/payment-status`),
  receipt: (id: string) => api.get<Receipt>(`/api/orders/${id}/receipt`),
};
