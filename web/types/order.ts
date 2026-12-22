import type { BadgeTone } from "@/components/ui";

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

/** One colour per status: open (gray/amber/blue), done (green), cancelled (red), returns (orange/pink/purple). */
export const ORDER_STATUS_TONES: Record<OrderStatus, BadgeTone> = {
  DRAFT: "gray",
  AWAITING_PAYMENT: "amber",
  PAID_PENDING_STOCK: "blue",
  COMPLETED: "green",
  CANCELLED: "red",
  RETURN_PROCESSING: "orange",
  PARTIALLY_RETURNED: "pink",
  RETURNED: "purple",
};

/** Line of `GET /api/orders/{id}` (FindOrder.Item). A return references the line by `orderItemId`. */
export type OrderItem = {
  orderItemId: string;
  productId: string;
  sku: string;
  name: string;
  unit: string;
  quantity: number;
  unitPrice: number;
  grossAmount: number;
  /** Line discount only. */
  discountAmount: number;
  /** Part of the order discount carried by this line (already deducted from `totalAmount`). */
  orderDiscountShare: number;
  /** What the customer pays for the line: gross − line discount − order discount share. */
  totalAmount: number;
};

/** Row of `GET /api/orders` (FindOrder.Summary): no lines. */
export type OrderSummary = {
  orderId: string;
  orderNumber: string;
  createdBy: string;
  createdAt: string;
  status: OrderStatus;
  totalAmount: number;
  currency: string;
  updatedAt: string;
  grossAmount: number;
  discountAmount: number;
};

export type OrderPage = { items: OrderSummary[]; page: number; size: number; hasNext: boolean };

/** `GET /api/orders/{id}` (FindOrder.Result). */
export type Order = {
  orderId: string;
  orderNumber: string;
  createdBy: string;
  createdAt: string;
  status: OrderStatus;
  grossAmount: number;
  discountAmount: number;
  totalAmount: number;
  currency: string;
  items: OrderItem[];
  updatedAt: string;
  cancelledAt: string | null;
  cancellationReason: string | null;
  /** `discountAmount` = `lineDiscountAmount` + `orderDiscountAmount`. */
  lineDiscountAmount: number;
  orderDiscountType: DiscountType | null;
  orderDiscountValue: number | null;
  orderDiscountAmount: number;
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
  /** Case-insensitive prefix of the order number. */
  orderNumber?: string;
  status?: OrderStatus;
  createdFrom?: string;
  createdTo?: string;
  page?: number;
  size?: number;
};
