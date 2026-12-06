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
