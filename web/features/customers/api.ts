import { api } from "@/lib/api";
import type { Customer, CustomerInput, CustomerStatus, CustomerUpdate } from "@/types/customer";
import type { PageResult } from "@/types/inventory";

function query(params: Record<string, string | number | undefined | null>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && value !== "") search.set(key, String(value));
  }
  const text = search.toString();
  return text ? `?${text}` : "";
}

export const customerApi = {
  /** `q` matches name, phone or email; `phone` is an exact match after normalisation. */
  search: (params: { q?: string; phone?: string; status?: CustomerStatus | ""; page?: number; size?: number }) =>
    api.get<PageResult<Customer>>(`/api/customers${query(params)}`),
  get: (customerId: string) => api.get<Customer>(`/api/customers/${customerId}`),
  create: (body: CustomerInput) => api.post<Customer>("/api/customers", body),
  update: (customerId: string, body: CustomerUpdate) => api.put<Customer>(`/api/customers/${customerId}`, body),
};
