import { api, newIdempotencyKey } from "@/lib/api";
import type { PageResult } from "@/types/inventory";
import type { DiscountPolicy, DiscountType, Order, OrderSearchParams } from "@/types/order";
import type { Checkout, OrderDetail, Payment, PaymentMethod } from "@/types/payment";

export const orderApi = {
  list: (params: OrderSearchParams = {}) => {
    const search = new URLSearchParams();
    for (const [key, value] of Object.entries(params)) {
      if (value !== undefined && value !== null && value !== "") search.set(key, String(value));
    }
    const text = search.toString();
    return api.get<PageResult<Order>>(`/api/orders${text ? `?${text}` : ""}`);
  },
  get: (orderId: string) => api.get<Order>(`/api/orders/${orderId}`),
  detail: (orderId: string) => api.get<OrderDetail>(`/api/orders/${orderId}/detail`),
  cancel: (orderId: string, reason: string) => api.post<Order>(`/api/orders/${orderId}/cancel`, { reason }),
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
  /** CASH completes the order at once; QR answers a PENDING payment to render and poll. */
  startPayment: (orderId: string, method: PaymentMethod, cashReceived?: number) =>
    api.post<Checkout>(`/api/orders/${orderId}/payments`, { method, cashReceived }),
  paymentStatus: (orderId: string) => api.get<Checkout>(`/api/orders/${orderId}/payment-status`),
};

/** Demo only: the mock VietQR provider lets the cashier play the customer. */
export const paymentApi = {
  mockConfirm: (paymentId: string) => api.post<Payment>(`/api/payments/${paymentId}/mock/confirm`),
  mockFail: (paymentId: string) => api.post<Payment>(`/api/payments/${paymentId}/mock/fail`),
};

export const discountPolicyApi = {
  get: () => api.get<DiscountPolicy>("/api/discounts/policy"),
  set: (maxPercent: number, maxAmount: number | null) =>
    api.put<DiscountPolicy>("/api/discounts/policy", { maxPercent, maxAmount }),
};
