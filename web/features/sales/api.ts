import { api } from "@/lib/api";
import type { PageResult } from "@/types/inventory";
import type { Order, OrderSearchParams } from "@/types/order";

/** Only the order lookup used by the returns screen is kept; the sales checkout calls were dropped in the merge. */
export const orderApi = {
  list: (params: OrderSearchParams = {}) => {
    const search = new URLSearchParams();
    for (const [key, value] of Object.entries(params)) {
      if (value !== undefined && value !== null && value !== "") search.set(key, String(value));
    }
    const text = search.toString();
    return api.get<PageResult<Order>>(`/api/orders${text ? `?${text}` : ""}`);
  },
};
