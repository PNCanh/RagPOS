/** Shapes returned by inventory-service (`/api/inventory/*`). Quantities are decimal strings or numbers. */
export type PageResult<T> = {
  items: T[];
  page: number;
  size: number;
  totalItems: number;
  totalPages: number;
};

export type Balance = {
  productId: string;
  unitCode: string;
  quantityScale: number;
  onHandQuantity: number;
  reservedQuantity: number;
  availableQuantity: number;
  minimumQuantity: number | null;
  lowStock: boolean;
  version: number;
  updatedAt: string;
};

export type BalanceSummary = {
  productCount: number;
  reservedTotal: number;
  lowStockCount: number;
};

export type MovementType = "STOCK_IN" | "STOCK_OUT" | "ADJUSTMENT" | "SALE_OUT" | "RETURN_IN";

export type StockTransaction = {
  transactionId: string;
  productId: string;
  movementType: MovementType;
  quantityDelta: number;
  onHandBefore: number;
  onHandAfter: number;
  reservedBefore: number;
  reservedAfter: number;
  orderId: string | null;
  orderItemId: string | null;
  reservationId: string | null;
  adjustmentId: string | null;
  receiptItemId: string | null;
  operationId: string;
  actorUserId: string | null;
  sourceService: string | null;
  reason: string;
  occurredAt: string;
};

/** Result of POST /api/inventory/stock-in | stock-out. */
export type StockMovementResult = {
  transaction: StockTransaction;
  balance: Balance;
};

export type ReservationAction = "RESERVE" | "RELEASE" | "COMMIT" | "EXPIRE" | "RECONCILE";

export type ReservationHistory = {
  historyId: string;
  reservationId: string;
  productId: string;
  action: ReservationAction;
  quantityDelta: number;
  reservedBefore: number;
  reservedAfter: number;
  actorUserId: string | null;
  sourceService: string | null;
  reason: string | null;
  occurredAt: string;
};

export const MOVEMENT_LABELS: Record<MovementType, string> = {
  STOCK_IN: "Nhập kho",
  STOCK_OUT: "Xuất kho",
  ADJUSTMENT: "Điều chỉnh",
  SALE_OUT: "Bán hàng",
  RETURN_IN: "Nhận trả",
};

export const RESERVATION_LABELS: Record<ReservationAction, string> = {
  RESERVE: "Giữ hàng",
  RELEASE: "Giải phóng",
  COMMIT: "Xuất theo đơn",
  EXPIRE: "Hết hạn giữ",
  RECONCILE: "Đối chiếu",
};

/** FR-INV10: a return receipt drafted by the warehouse and confirmed once the goods are counted. */
export type ReceiptStatus = "DRAFT" | "CONFIRMED";

export type ReturnReceiptItem = {
  receiptItemId: string;
  returnItemId: string;
  orderItemId: string;
  productId: string;
  saleTransactionId: string;
  receivedQuantity: number;
  sellableQuantity: number;
  damagedQuantity: number;
  conditionNote: string | null;
};

export type ReturnReceipt = {
  receiptId: string;
  returnId: string;
  orderId: string;
  status: ReceiptStatus;
  receivedBy: string;
  receivedAt: string | null;
  note: string | null;
  /** operation_requests id of the RETURN_IN movements; set once CONFIRMED. */
  stockOperationId: string | null;
  createdAt: string;
  items: ReturnReceiptItem[];
};

export type ReceiptLine = { returnItemId: string; sellableQuantity: number; damagedQuantity: number; conditionNote?: string };
