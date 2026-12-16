import { api } from "@/lib/api";
import type { Order, OrderPage, OrderSearchParams } from "@/types/order";

/** Only the order lookups used by the returns screen are kept. */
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
