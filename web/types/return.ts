/** Shapes returned by order-service `/api/returns` (FR-POS11). */
export type ReturnStatus = "REQUESTED" | "APPROVED" | "REJECTED" | "PROCESSING" | "COMPLETED";
export type RefundStatus = "NONE" | "PENDING" | "SUCCEEDED" | "FAILED";
export type StockReturnStatus = "NOT_REQUIRED" | "PENDING" | "PARTIAL" | "RECEIVED";

export const RETURN_STATUS_LABELS: Record<ReturnStatus, string> = {
  REQUESTED: "Chờ duyệt",
  APPROVED: "Đã duyệt, chờ hoàn tiền",
  REJECTED: "Đã từ chối",
  PROCESSING: "Đã hoàn tiền, chờ nhận hàng",
  COMPLETED: "Hoàn tất",
};

export const REFUND_STATUS_LABELS: Record<RefundStatus, string> = {
  NONE: "Chưa hoàn",
  PENDING: "Đang hoàn",
  SUCCEEDED: "Đã hoàn",
  FAILED: "Hoàn thất bại",
};

export const STOCK_RETURN_STATUS_LABELS: Record<StockReturnStatus, string> = {
  NOT_REQUIRED: "Chưa duyệt",
  PENDING: "Chưa nhận",
  PARTIAL: "Nhận một phần",
  RECEIVED: "Đã nhận đủ",
};

export type ReturnItem = {
  returnItemId: string;
  orderItemId: string;
  productId: string;
  sku: string;
  productName: string;
  unitCode: string;
  quantityScale: number;
  soldQuantity: number;
  unitPrice: number;
  requestedQuantity: number;
  approvedQuantity: number;
  approvedRefundAmount: number;
  receivedQuantity: number;
  refundedQuantity: number;
};

export type ReturnRequest = {
  canReceiveStock: boolean;
  incidents?: {incidentId:string; description:string; discrepancyType:string; receiptId:string; reportedAt:string}[];
  returnId: string;
  orderId: string;
  orderNumber: string;
  status: ReturnStatus;
  reason: string;
  /** Expected refund while REQUESTED, the approved refund afterwards. */
  refundAmount: number;
  currency: string;
  paymentId: string | null;
  refundId: string | null;
  refundStatus: RefundStatus;
  /** How the money goes back to the customer. */
  refundMethod: RefundMethod;
  stockReturnStatus: StockReturnStatus;
  stockOperationId: string | null;
  requestedBy: string;
  approvedBy: string | null;
  decidedAt: string | null;
  decisionReason: string | null;
  createdAt: string;
  updatedAt: string;
  items: ReturnItem[];
  /** Only on the approve response when Payment refused the refund. */
  refundErrorCode?: string;
};

export type RefundMethod = "CASH" | "TRANSFER";

export const REFUND_METHOD_LABELS: Record<RefundMethod, string> = {
  CASH: "Tiền mặt",
  TRANSFER: "Chuyển khoản",
};

/** `GET /api/returns` page (ReturnView.Page). */
export type ReturnPage = { items: ReturnRequest[]; page: number; size: number; totalElements: number; totalPages: number };

export type ReturnLine = { orderItemId: string; quantity: number };
