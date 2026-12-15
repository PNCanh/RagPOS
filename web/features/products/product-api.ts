import { api } from "@/lib/api";
import type { PageResult } from "@/types/inventory";
import type { Category, Product, ProductInput, ProductStatus, ProductUpdate } from "@/types/product";

function query(params: Record<string, string | number | boolean | undefined | null>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && value !== "") search.set(key, String(value));
  }
  const text = search.toString();
  return text ? `?${text}` : "";
}

export const productApi = {
  categories: () => api.get<Category[]>("/api/categories"),
  createCategory: (categoryName: string) => api.post<Category>("/api/categories", { categoryName }),
  updateCategory: (categoryId: string, body: Partial<Pick<Category, "categoryName" | "status">>) =>
    api.put<Category>(`/api/categories/${categoryId}`, body),
  search: (params: { q?: string; categoryId?: string; status?: ProductStatus | ""; page?: number; size?: number }) =>
    api.get<PageResult<Product>>(`/api/products${query(params)}`),
  /** Batch lookup by id (used to label inventory rows); returns only products the tenant owns. */
  byIds: async (ids: string[]): Promise<Record<string, Product>> => {
    if (!ids.length) return {};
    const result = await api.get<PageResult<Product>>(`/api/products?ids=${ids.join(",")}&size=${ids.length}`);
    return Object.fromEntries(result.items.map((item) => [item.productId, item]));
  },
  get: (productId: string) => api.get<Product>(`/api/products/${productId}`),
  create: (body: ProductInput) => api.post<Product>("/api/products", body),
  update: (productId: string, body: ProductUpdate) => api.put<Product>(`/api/products/${productId}`, body),
};
