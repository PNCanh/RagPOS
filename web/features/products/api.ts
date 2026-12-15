import { apiFetch } from "@/lib/api-client";
import {
  isCategoryList,
  isCategoryRecord,
  isInitialStockStatusViewFor,
  isOperationStatusViewFor,
  isPagedProductResult,
  isProductDetailView,
  isProductExportList,
  isProductView,
} from "@/lib/response-validators";
import type {
  CategoryRecord,
  CategoryStatus,
  InitialStockStatusView,
  OperationStatusView,
  PagedResult,
  ProductDetailView,
  ProductExportRow,
  ProductOperationType,
  ProductStatus,
  ProductView,
} from "@/types/product-inventory";

export async function listCategories(status?: CategoryStatus): Promise<CategoryRecord[]> {
  const query = status ? `?status=${encodeURIComponent(status)}` : "";
  return apiFetch<CategoryRecord[]>(`/api/categories${query}`, {
    validateResponse: isCategoryList,
  });
}

export async function createCategory(
  categoryName: string,
  idempotencyKey: string,
): Promise<CategoryRecord> {
  return apiFetch<CategoryRecord>("/api/categories", {
    method: "POST",
    idempotencyKey,
    body: { categoryName },
    validateResponse: isCategoryRecord,
  });
}

export async function renameCategory(
  categoryId: string,
  categoryName: string,
  idempotencyKey: string,
): Promise<CategoryRecord> {
  return apiFetch<CategoryRecord>(`/api/categories/${encodeURIComponent(categoryId)}`, {
    method: "PATCH",
    idempotencyKey,
    body: { categoryName },
    validateResponse: (v): v is CategoryRecord => isCategoryRecord(v) && v.categoryId === categoryId,
  });
}

export async function toggleCategoryStatus(
  categoryId: string,
  targetAction: "activate" | "deactivate",
  idempotencyKey: string,
): Promise<CategoryRecord> {
  return apiFetch<CategoryRecord>(
    `/api/categories/${encodeURIComponent(categoryId)}/${targetAction}`,
    {
      method: "POST",
      idempotencyKey,
      validateResponse: (v): v is CategoryRecord => isCategoryRecord(v) && v.categoryId === categoryId,
    },
  );
}

export async function searchProducts({
  q,
  categoryId,
  status,
  page = 0,
  size = 20,
}: {
  q?: string;
  categoryId?: string;
  status?: ProductStatus | "";
  page?: number;
  size?: number;
}): Promise<PagedResult<ProductView>> {
  const params = new URLSearchParams();
  if (q && q.trim()) params.set("q", q.trim());
  if (categoryId) params.set("categoryId", categoryId);
  if (status) params.set("status", status);
  params.set("page", String(page));
  params.set("size", String(size));
  return apiFetch<PagedResult<ProductView>>(`/api/products?${params.toString()}`, {
    validateResponse: isPagedProductResult,
  });
}

export async function getProductDetail(productId: string): Promise<ProductDetailView> {
  return apiFetch<ProductDetailView>(`/api/products/${encodeURIComponent(productId)}`, {
    validateResponse: (v): v is ProductDetailView =>
      isProductDetailView(v) && v.product.productId === productId,
  });
}

export async function fetchProductExportRows({
  q,
  categoryId,
  status,
}: {
  q?: string;
  categoryId?: string;
  status?: ProductStatus | "";
}): Promise<ProductExportRow[]> {
  const params = new URLSearchParams();
  if (q && q.trim()) params.set("q", q.trim());
  if (categoryId) params.set("categoryId", categoryId);
  if (status) params.set("status", status);
  const qs = params.toString();
  return apiFetch<ProductExportRow[]>(`/api/products/export${qs ? `?${qs}` : ""}`, {
    validateResponse: isProductExportList,
  });
}

export interface CreateProductInput {
  productName: string;
  sku: string | null;
  barcode: string | null;
  unitCode: string;
  sellingPrice: number;
  categoryId: string | null;
  initialQuantity: number;
}

export async function createProduct(
  payload: CreateProductInput,
  idempotencyKey: string,
): Promise<ProductView> {
  return apiFetch<ProductView>("/api/products", {
    method: "POST",
    idempotencyKey,
    body: payload,
    validateResponse: isProductView,
  });
}

export interface UpdateProductInput {
  expectedVersion: number;
  productName?: string;
  sellingPrice?: number;
  /** omit property to keep existing, null to clear, string to set */
  barcode?: string | null;
  /** omit property to keep existing, null to clear, string to set */
  categoryId?: string | null;
}

export async function updateProduct(
  productId: string,
  payload: UpdateProductInput,
  idempotencyKey: string,
): Promise<ProductView> {
  return apiFetch<ProductView>(`/api/products/${encodeURIComponent(productId)}`, {
    method: "PUT",
    idempotencyKey,
    body: payload,
    validateResponse: (v): v is ProductView => isProductView(v) && v.productId === productId,
  });
}

export async function changeProductStatus(
  productId: string,
  action: "discontinue" | "reactivate",
  expectedVersion: number,
  idempotencyKey: string,
): Promise<ProductView> {
  return apiFetch<ProductView>(`/api/products/${encodeURIComponent(productId)}/${action}`, {
    method: "POST",
    idempotencyKey,
    body: { expectedVersion },
    validateResponse: (v): v is ProductView => isProductView(v) && v.productId === productId,
  });
}

export async function retryInitialStock(
  productId: string,
  idempotencyKey: string,
): Promise<InitialStockStatusView> {
  return apiFetch<InitialStockStatusView>(
    `/api/products/${encodeURIComponent(productId)}/initial-stock/retry`,
    {
      method: "POST",
      idempotencyKey,
      validateResponse: (v): v is InitialStockStatusView =>
        isInitialStockStatusViewFor(productId, v),
    },
  );
}

export async function lookupProductOperation(
  operationType: ProductOperationType | string,
  requestKey: string,
  expectedResourceId?: string | null,
): Promise<OperationStatusView> {
  return apiFetch<OperationStatusView>(
    `/api/products/operations/${encodeURIComponent(operationType)}/${encodeURIComponent(requestKey)}`,
    {
      validateResponse: (v): v is OperationStatusView =>
        isOperationStatusViewFor(operationType, requestKey, v, expectedResourceId),
    },
  );
}

// Branch screens (/products, /sales, /returns) use these object-style clients.
export { productApi } from "./product-api";
