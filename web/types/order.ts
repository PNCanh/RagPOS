/** Shapes returned by order-service (`/api/orders`, `/api/discounts/policy`). */
export type OrderStatus =
  | "DRAFT"
  | "AWAITING_PAYMENT"
  | "PAID_PENDING_STOCK"
  | "COMPLETED"
  | "CANCELLED"
  | "RETURN_PROCESSING"
  | "PARTIALLY_RETURNED"
  | "RETURNED";

export const ORDER_STATUS_LABELS: Record<OrderStatus, string> = {
  DRAFT: "Nháp",
  AWAITING_PAYMENT: "Chờ thanh toán",
  PAID_PENDING_STOCK: "Đã thu, chờ trừ kho",
  COMPLETED: "Hoàn tất",
  CANCELLED: "Đã hủy",
  RETURN_PROCESSING: "Đang xử lý trả hàng",
  PARTIALLY_RETURNED: "Trả một phần",
  RETURNED: "Đã trả hàng",
};

export type OrderItem = {
  orderItemId: string;
  productId: string;
  sku: string;
  productName: string;
  unitCode: string;
  quantityScale: number;
  quantity: number;
  unitPrice: number;
  grossLineAmount: number;
  lineDiscountAmount: number;
  lineTotalAmount: number;
};

export type Order = {
  orderId: string;
  orderNumber: string;
  status: OrderStatus;
  customerId: string | null;
  createdBy: string;
  grossAmount: number;
  discountAmount: number;
  totalAmount: number;
  currency: string;
  paymentId: string | null;
  reservationId: string | null;
  /** Only while AWAITING_PAYMENT: when the stock hold lapses. */
  reservationExpiresAt: string | null;
  confirmedAt: string | null;
  paidAt: string | null;
  completedAt: string | null;
  cancelledAt: string | null;
  cancellationReason: string | null;
  createdAt: string;
  updatedAt: string;
  items: OrderItem[];
};

export type DiscountType = "PERCENT" | "AMOUNT";

export type DiscountPolicy = {
  configured: boolean;
  maxPercent: number;
  maxAmount: number | null;
  updatedAt: string | null;
};

export type OrderHistoryEntry = {
  historyId: string;
  action: string;
  oldStatus: OrderStatus | null;
  newStatus: OrderStatus;
  actorUserId: string | null;
  sourceService: string | null;
  details: Record<string, unknown> | null;
  occurredAt: string;
};

export const ORDER_ACTION_LABELS: Record<string, string> = {
  CREATE: "Tạo đơn nháp",
  ITEM_ADDED: "Thêm sản phẩm",
  ITEM_UPDATED: "Sửa số lượng",
  ITEM_REMOVED: "Bỏ sản phẩm",
  DISCOUNT_APPLIED: "Áp dụng giảm giá",
  CUSTOMER_SET: "Gắn khách hàng",
  CONFIRM: "Xác nhận, giữ hàng",
  REOPEN: "Mở lại để sửa",
  PAYMENT_STARTED: "Bắt đầu thu tiền",
  PAYMENT_FAILED: "Thanh toán không thành công",
  PAID: "Đã thu tiền",
  STOCK_PENDING: "Chờ trừ kho",
  COMPLETE: "Hoàn tất, đã trừ kho",
  CANCEL: "Hủy đơn",
};

export type OrderSearchParams = {
  from?: string;
  to?: string;
  status?: OrderStatus;
  createdBy?: string;
  q?: string;
  productId?: string;
  page?: number;
  size?: number;
};
