export type RoleCode = "OWNER" | "MANAGER" | "CASHIER" | "WAREHOUSE_STAFF" | "ADMIN";

export interface AuthProfile {
  userId: string;
  tenantId: string | null;
  businessName: string | null;
  fullName: string | null;
  email: string | null;
  phone: string | null;
  role: RoleCode;
  permissions: string[];
  mustChangePassword: boolean;
  mustSetupPin: boolean;
}

export type ProductOperationType =
  | "CREATE_PRODUCT"
  | "UPDATE_PRODUCT"
  | "CHANGE_PRODUCT_STATUS"
  | "CREATE_CATEGORY"
  | "UPDATE_CATEGORY"
  | "RETRY_INITIAL_STOCK";

export type InventoryOperationType =
  | "STOCK_IN"
  | "STOCK_OUT"
  | "COMPENSATE_STOCK"
  | "UPDATE_THRESHOLD"
  | "OPEN_COUNT_SESSION"
  | "EXTEND_COUNT_SESSION"
  | "CANCEL_COUNT_SESSION"
  | "SUBMIT_COUNT"
  | "APPROVE_ADJUSTMENT"
  | "REJECT_ADJUSTMENT"
  | "WITHDRAW_ADJUSTMENT"
  | "RECHECK_RESERVATION";

export type CanonicalOperationType = ProductOperationType | InventoryOperationType;

export const PRODUCT_OPERATION_TYPES: readonly ProductOperationType[] = [
  "CREATE_PRODUCT",
  "UPDATE_PRODUCT",
  "CHANGE_PRODUCT_STATUS",
  "CREATE_CATEGORY",
  "UPDATE_CATEGORY",
  "RETRY_INITIAL_STOCK",
] as const;

export const INVENTORY_OPERATION_TYPES: readonly InventoryOperationType[] = [
  "STOCK_IN",
  "STOCK_OUT",
  "COMPENSATE_STOCK",
  "UPDATE_THRESHOLD",
] as const;

export type RejectionClass =
  | "DEFINITIVE_BUSINESS_REJECTION"
  | "IDEMPOTENCY_CONFLICT"
  | "IN_PROGRESS"
  | "TRANSIENT_OR_UNCERTAIN"
  | "AUTH_OR_PERMISSION";

export interface LineErrorDto {
  lineIndex: number;
  productId: string;
  code: string;
  message: string;
  availableQuantity?: number | null;
}

export interface ApiErrorResponse {
  timestamp?: string;
  status?: number;
  code: string;
  rejectionClass?: RejectionClass;
  message: string;
  fieldErrors?: Record<string, string>;
  lineErrors?: LineErrorDto[];
}

export type CategoryStatus = "ACTIVE" | "INACTIVE";

export interface CategoryRecord {
  categoryId: string;
  tenantId?: string;
  categoryName: string;
  status: CategoryStatus;
  createdAt: string;
  updatedAt: string;
}

export type ProductStatus = "ACTIVE" | "INACTIVE" | "DISCONTINUED";
export type InitialStockIntentType = "ZERO_BALANCE_INIT" | "POSITIVE_INITIAL_STOCK";
export type InitialStockStatus = "PENDING" | "RETRY_REQUIRED" | "SUCCEEDED" | "FAILED";

export interface ProductView {
  productId: string;
  tenantId: string;
  categoryId: string | null;
  categoryName: string | null;
  sku: string;
  barcode: string | null;
  productName: string;
  unitCode: string;
  quantityScale: number;
  sellingPrice: number;
  currency: string;
  status: ProductStatus;
  version: number;
  priceUpdatedAt: string;
  modifiedBy: string;
  createdAt: string;
  updatedAt: string;
  initialStockIntentType: InitialStockIntentType | null;
  initialStockStatus: InitialStockStatus | null;
  initialQuantity: number | null;
  inventoryVoucherId: string | null;
  initialStockLastError: string | null;
}

export interface ProductChangeLogView {
  logId: string;
  action: string;
  beforeData: string | null;
  afterData: string | null;
  actorUserId: string | null;
  occurredAt: string;
}

export interface ProductDetailView {
  product: ProductView;
  recentChanges: ProductChangeLogView[];
}

export interface ProductExportRow {
  sku: string;
  barcode: string | null;
  productName: string;
  categoryName: string | null;
  unitCode: string;
  sellingPrice: number;
  currency: string;
  status: ProductStatus;
}

export interface PagedResult<T> {
  items: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface InitialStockStatusView {
  productId: string;
  intentType: InitialStockIntentType;
  status: InitialStockStatus;
  initialQuantity: number;
  inventoryVoucherId: string | null;
  lastError: string | null;
}

export type OperationLookupStatus =
  | "NOT_FOUND"
  | "PROCESSING"
  | "SUCCEEDED"
  | "FAILED"
  | "NEEDS_RECONCILIATION";

export interface OperationStatusView {
  operationType: string;
  requestKey: string;
  status: OperationLookupStatus;
  resourceId: string | null;
  resourceCode: string | null;
  initialStockStatus?: InitialStockStatus | null;
  errorCode: string | null;
  rejectionClass: RejectionClass | null;
  errorMessage: string | null;
  updatedAt: string | null;
}

export type StockStatus = "OUT_OF_STOCK" | "ALL_RESERVED" | "LOW_STOCK" | "NORMAL";

export interface InventoryBalanceView {
  productId: string;
  sku: string;
  barcode: string | null;
  productName: string;
  unitCode: string;
  quantityScale: number;
  productStatus: ProductStatus;
  balanceInitialized: boolean;
  onHandQuantity: number | null;
  reservedQuantity: number | null;
  availableQuantity: number | null;
  minimumQuantity: number | null;
  stockStatus: StockStatus | null;
  isUnderThreshold: boolean;
  balanceVersion: number | null;
  updatedAt: string | null;
  activeCountLocked: boolean;
  hasPendingNegativeAdjustment?: boolean;
}

export interface BalanceListResponse {
  items: InventoryBalanceView[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  fetchedAt: string;
}

export type StockInReasonCode = "NEW_PURCHASE" | "REPLENISHMENT" | "GIFT_RECEIVED" | "OTHER";
export type StockOutReasonCode =
  | "DAMAGED"
  | "EXPIRED"
  | "LOSS"
  | "INTERNAL_USE"
  | "GIFT"
  | "RETURN_TO_SUPPLIER"
  | "OTHER";

export interface VoucherLineResult {
  transactionId: string;
  productId: string;
  sku: string | null;
  productName: string | null;
  unitCode: string;
  deltaQuantity: number;
  beforeOnHand: number;
  afterOnHand: number;
  beforeReserved: number;
  afterReserved: number;
  afterAvailable: number;
}

export interface VoucherResult {
  voucherId: string;
  voucherCode: string;
  voucherType: string;
  reasonCode: string;
  reasonDetail: string | null;
  sourceName: string | null;
  note: string | null;
  createdBy: string;
  createdAt: string;
  alertId: string | null;
  lines: VoucherLineResult[];
  replayed: boolean;
}

export interface CompensateResult {
  compensationTransactionId: string;
  originalTransactionId: string;
  productId: string;
  movementType: string;
  deltaQuantity: number;
  beforeOnHand: number;
  afterOnHand: number;
  beforeReserved: number;
  afterReserved: number;
  afterAvailable: number;
  unitCode: string;
  reasonCode: string;
  reasonDetail: string;
  createdAt: string;
  replayed: boolean;
}

export interface LedgerEntryView {
  transactionId: string;
  productId: string;
  sku: string | null;
  productName: string | null;
  movementType: string;
  deltaQuantity: number;
  beforeOnHand: number;
  afterOnHand: number;
  beforeReserved: number;
  afterReserved: number;
  unitCode: string;
  quantityScale: number;
  voucherId: string | null;
  voucherCode: string | null;
  voucherType: string | null;
  sourceName: string | null;
  note: string | null;
  isInitialStock: boolean;
  reasonCode: string | null;
  reasonDetail: string | null;
  compensatesTransactionId: string | null;
  compensatedByTransactionId: string | null;
  compensatedByTransactionIds?: string[];
  canCompensate: boolean;
  referenceId: string | null;
  referenceType: string | null;
  actorUserId: string | null;
  sourceService?: string | null;
  createdAt: string;
}

export interface PagedLedgerView {
  items: LedgerEntryView[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export type InventoryAlertType =
  | "DAMAGE_LOSS_STOCK_OUT"
  | "RECONCILIATION_OVERDUE"
  | "LATE_PAYMENT_AFTER_RELEASE"
  | "RETURN_DAMAGED"
  | "RETURN_DISCREPANCY";

export interface AlertView {
  alertId: string;
  alertType: InventoryAlertType;
  referenceType: string;
  referenceId: string;
  title: string;
  voucherId: string | null;
  actorUserId: string | null;
  reasonCode: string | null;
  summaryPayloadJson: string;
  status: "UNREAD" | "READ" | "ACKNOWLEDGED";
  acknowledgedAt: string | null;
  acknowledgedBy: string | null;
  createdAt: string;
}

export interface PollAlertsResponse {
  items: AlertView[];
  unacknowledgedCount: number;
  unreadCount: number;
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  polledAt: string;
}

export type CountSessionStatus = "OPEN" | "COMPLETED" | "CANCELLED" | "EXPIRED";

export type AdjustmentStatus = "PENDING" | "APPROVED" | "REJECTED" | "WITHDRAWN";

export type DiscrepancyReasonCode =
  | "DAMAGED"
  | "LOST"
  | "UNRECORDED_SALE"
  | "WRONG_RECORD"
  | "UNKNOWN"
  | "OTHER";

export interface CountSessionView {
  sessionId: string;
  productId: string;
  status: CountSessionStatus;
  openedAt: string;
  expiresAt: string;
  extensionCount: number;
  maxExtensions: number;
  recountOfAdjustmentId: string | null;
  recountOfCountId: string | null;
  sourceIncidentId: string | null;
  resumedExisting: boolean;
}

export interface ActiveSessionResponse {
  activeSession: CountSessionView | null;
  serverNow?: string | null;
}

export type ApprovalBlockedReason =
  | "NO_OTHER_OWNER_APPROVER"
  | "APPROVER_VERIFICATION_UNAVAILABLE";

export interface CountPreviewResult {
  cutoffSystemQuantity: number;
  actualQuantity: number;
  deltaQuantity: number;
  reasonRequired: boolean;
}

export interface CountSubmissionResult {
  countId: string;
  sessionId: string;
  productId: string;
  sessionStatus: CountSessionStatus;
  systemQuantity: number;
  actualQuantity: number;
  deltaQuantity: number;
  reasonCode: DiscrepancyReasonCode | null;
  note: string | null;
  adjustmentId: string | null;
  adjustmentStatus: AdjustmentStatus | null;
  approvalBlockedReason: ApprovalBlockedReason | null;
  recountOfCountId: string | null;
  recountOfAdjustmentId: string | null;
  sourceIncidentId: string | null;
  countedAt: string;
  newlySubmitted: boolean;
}

export interface CountSessionHistoryView {
  sessionId: string;
  productId: string;
  sku: string | null;
  productName: string | null;
  unitCode: string | null;
  quantityScale: number | null;
  status: CountSessionStatus;
  openedAt: string;
  expiresAt: string;
  extensionCount: number;
  maxExtensions: number;
  countedBy: string;
  recountOfAdjustmentId: string | null;
  recountOfCountId: string | null;
  sourceIncidentId: string | null;
  closedAt: string | null;
  closedReason: string | null;
  closedBy: string | null;
  countId: string | null;
  systemQuantity: number | null;
  actualQuantity: number | null;
  deltaQuantity: number | null;
  reasonCode: DiscrepancyReasonCode | null;
  note: string | null;
  countedAt: string | null;
  adjustmentId: string | null;
  adjustmentStatus: AdjustmentStatus | null;
}

export interface PagedSessionsView {
  items: CountSessionHistoryView[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface AdjustmentHistoryView {
  adjustmentId: string;
  countId: string;
  sessionId: string;
  productId: string;
  sku: string | null;
  productName: string | null;
  unitCode: string | null;
  quantityScale: number | null;
  status: AdjustmentStatus;
  requestedBy: string;
  decidedBy: string | null;
  decisionReason: string | null;
  withdrawReason: string | null;
  approvedLedgerTxId: string | null;
  decidedAt: string | null;
  withdrawnAt: string | null;
  createdAt: string;
  isOverdue: boolean;
  pendingHours: number;
  systemQuantity: number;
  actualQuantity: number;
  deltaQuantity: number;
  reasonCode: DiscrepancyReasonCode | null;
  note: string | null;
  countedAt: string;
  recountOfAdjustmentId: string | null;
  recountOfCountId: string | null;
  sourceIncidentId: string | null;
  currentOnHand: number | null;
  currentReserved: number | null;
  projectedOnHand: number | null;
  canApprove: boolean;
  canWithdraw: boolean;
}

export type ReservationStatus = "ACTIVE" | "COMMITTED" | "RELEASED" | "EXPIRED";

export type PriceVerificationStatus =
  | "PENDING_POST_CHECK"
  | "VERIFIED"
  | "PRICE_MISMATCH_RELEASED";

export type ReservationHistoryAction =
  | "RESERVE"
  | "RELEASE"
  | "COMMIT"
  | "EXPIRE"
  | "RECONCILE";

export interface ActiveReservationLine {
  reservationId: string;
  orderId: string;
  quantity: number;
  reservedAt: string;
  expiresAt: string;
  status: ReservationStatus;
  priceVerificationStatus: PriceVerificationStatus;
  requiresReconciliation: boolean;
}

export interface ProductReservationsView {
  productId: string;
  reservedTotal: number;
  snapshotAt: string;
  lines: ActiveReservationLine[];
}

export interface ReservationHistoryItem {
  historyId: string;
  reservationId: string;
  orderId: string;
  productId: string;
  sku: string | null;
  productName: string | null;
  unitCode: string | null;
  quantityScale: number | null;
  action: ReservationHistoryAction;
  quantityDelta: number;
  reservedBefore: number;
  reservedAfter: number;
  actorUserId: string | null;
  sourceService: string | null;
  reason: string | null;
  occurredAt: string;
}

export interface ReservationHistoryPage {
  items: ReservationHistoryItem[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface ReconciliationItemView {
  reservationId: string;
  orderId: string;
  status: ReservationStatus;
  priceVerificationStatus: PriceVerificationStatus;
  requiresReconciliation: boolean;
  expiresAt: string;
  lastReconciliationAt: string | null;
  nextReconciliationAt: string | null;
  reconciliationAttempts: number;
  reconciliationAlertedAt: string | null;
  lastOutcome: string | null;
  lastDetail: string | null;
  lastCheckedAt: string | null;
  canManualRecheck: boolean;
}

export interface ReconciliationQueuePage {
  items: ReconciliationItemView[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface RecheckResult {
  reconciliationId: string;
  reservationId: string;
  orderId: string;
  reservationStatus: ReservationStatus;
  requiresReconciliation: boolean;
  outcome: string;
  detail: string | null;
  occurredAt: string;
}


export interface PagedAdjustmentsView {
  items: AdjustmentHistoryView[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface AdjustmentDecisionResult {
  adjustmentId: string;
  countId: string;
  productId: string;
  status: AdjustmentStatus;
  deltaQuantity: number;
  transactionId: string | null;
  onHandBefore: number | null;
  onHandAfter: number | null;
  reservedAfter: number | null;
  decisionReason: string | null;
  withdrawReason: string | null;
  decidedAt: string | null;
  withdrawnAt: string | null;
  replayed: boolean;
}
