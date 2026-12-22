export type GroupBy = "day" | "week" | "month";
export type ProductSort = "revenue" | "quantity";

export type SyncInfo = {
  dataVersion: number;
  lastDataAppliedAt: string | null;
  /** READY | PARTIAL | SYNCING | ERROR | NO_DATA */
  syncStatus: string;
  lastSuccessfulReconcileAt: string | null;
};

export const SYNC_STATUS_LABELS: Record<string, string> = {
  READY: "Đã đối chiếu đủ",
  PARTIAL: "Còn dữ liệu chờ xử lý",
  SYNCING: "Đang đồng bộ",
  ERROR: "Lỗi đối chiếu",
  NO_DATA: "Chưa có dữ liệu",
};

export type RevenueTotals = {
  salesAmount: number;
  refundAmount: number;
  netAmount: number;
  completedOrderCount: number;
};

export type RevenueRow = RevenueTotals & {
  period: string;
  periodStart: string;
  periodEnd: string;
  label: string;
};

/** Sales by completion day and refunds by refund day over the whole range; QR counts as transfer. */
export type PaymentMethodTotals = {
  cashSalesAmount: number;
  transferSalesAmount: number;
  cashRefundAmount: number;
  transferRefundAmount: number;
};

export type RevenueReport = {
  from: string;
  to: string;
  groupBy: GroupBy;
  timeZone: string;
  currency: string;
  sync: SyncInfo;
  totals: RevenueTotals;
  rows: RevenueRow[];
  byMethod: PaymentMethodTotals;
};

export type ProductRow = {
  productId: string;
  sku: string | null;
  productName: string | null;
  unitCode: string;
  soldQuantity: number;
  returnedQuantity: number;
  netQuantity: number;
  salesAmount: number;
  refundAmount: number;
  netAmount: number;
};

export type ProductReport = {
  from: string;
  to: string;
  sort: ProductSort;
  productId: string | null;
  timeZone: string;
  currency: string;
  sync: SyncInfo;
  totals: RevenueTotals;
  unallocatedRefundAmount: number;
  rows: ProductRow[];
};

export type ReportSnapshot = {
  snapshotId: string;
  reportType: "TIME" | "PRODUCT";
  startDate: string;
  endDate: string;
  dataVersion: number;
  syncStatus: string;
  createdAt: string;
};

export type ReportExport = {
  exportId: string;
  snapshotId: string;
  status: "PENDING" | "READY" | "FAILED";
  fileName: string | null;
};
