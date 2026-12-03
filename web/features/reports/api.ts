import { api, newIdempotencyKey } from "@/lib/api";
import type { GroupBy, ProductReport, ProductSort, ReportExport, ReportSnapshot, RevenueReport } from "@/types/report";

function query(params: Record<string, string | undefined>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value) search.set(key, value);
  }
  return `?${search.toString()}`;
}

export const reportApi = {
  revenue: (from: string, to: string, groupBy: GroupBy) =>
    api.get<RevenueReport>(`/api/reports/revenue${query({ from, to, groupBy })}`),
  products: (from: string, to: string, sort: ProductSort, productId?: string) =>
    api.get<ProductReport>(`/api/reports/products${query({ from, to, sort, productId })}`),
  snapshot: (body: { reportType: "TIME" | "PRODUCT"; from: string; to: string; groupBy?: GroupBy; sort?: ProductSort }) =>
    api.post<ReportSnapshot>("/api/reports/snapshots", body),
  export: (snapshotId: string) =>
    api.post<ReportExport>("/api/reports/exports", { snapshotId }, { idempotencyKey: newIdempotencyKey() }),
  /** Same-origin link; the session cookie travels with it, so a plain navigation downloads the file. */
  exportFileUrl: (exportId: string) => `/api/reports/exports/${exportId}/file`,
};
