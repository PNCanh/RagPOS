import type {
  ActiveReservationLine,
  ActiveSessionResponse,
  AdjustmentDecisionResult,
  AdjustmentHistoryView,
  AlertView,
  BalanceListResponse,
  CategoryRecord,
  CompensateResult,
  CountPreviewResult,
  CountSessionHistoryView,
  CountSessionView,
  CountSubmissionResult,
  InitialStockStatusView,
  InventoryBalanceView,
  LedgerEntryView,
  OperationStatusView,
  PagedAdjustmentsView,
  PagedLedgerView,
  PagedResult,
  PagedSessionsView,
  PollAlertsResponse,
  ProductDetailView,
  ProductExportRow,
  ProductReservationsView,
  ProductView,
  RecheckResult,
  ReconciliationItemView,
  ReconciliationQueuePage,
  ReservationHistoryItem,
  ReservationHistoryPage,
  VoucherLineResult,
  VoucherResult,
} from "@/types/product-inventory";

function isRecord(v: unknown): v is Record<string, unknown> {
  return Boolean(v && typeof v === "object" && !Array.isArray(v));
}

function isNonEmptyString(v: unknown): v is string {
  return typeof v === "string" && v.trim().length > 0;
}

function isNullableString(v: unknown): v is string | null | undefined {
  return v === null || v === undefined || typeof v === "string";
}

function isFiniteNumber(v: unknown): v is number {
  return typeof v === "number" && Number.isFinite(v);
}

const CATEGORY_STATUSES = new Set(["ACTIVE", "INACTIVE"]);
const PRODUCT_STATUSES = new Set(["ACTIVE", "INACTIVE", "DISCONTINUED"]);
const INITIAL_STOCK_STATUSES = new Set(["PENDING", "RETRY_REQUIRED", "SUCCEEDED", "FAILED"]);
const INITIAL_INTENT_TYPES = new Set(["ZERO_BALANCE_INIT", "POSITIVE_INITIAL_STOCK"]);
const OP_LOOKUP_STATUSES = new Set([
  "NOT_FOUND",
  "PROCESSING",
  "SUCCEEDED",
  "FAILED",
  "NEEDS_RECONCILIATION",
]);
const REJECTION_CLASSES = new Set([
  "DEFINITIVE_BUSINESS_REJECTION",
  "IDEMPOTENCY_CONFLICT",
  "IN_PROGRESS",
  "TRANSIENT_OR_UNCERTAIN",
  "AUTH_OR_PERMISSION",
]);
const STOCK_STATUSES = new Set(["OUT_OF_STOCK", "ALL_RESERVED", "LOW_STOCK", "NORMAL"]);
const INTEGER_UNITS = new Set(["cai", "chai", "lon", "hop", "goi", "tui", "thung", "bo"]);
const DECIMAL_UNITS = new Set(["kg", "lit"]);

function toScaledInt(value: number, scale: number): number | null {
  if (!Number.isFinite(value) || !Number.isInteger(scale) || scale < 0 || scale > 3) {
    return null;
  }
  const factor = Math.pow(10, scale);
  const scaled = value * factor;
  const rounded = Math.round(scaled);
  if (Math.abs(scaled - rounded) > 1e-6) {
    return null;
  }
  return rounded;
}

function isValidUnitScale(unitCode: unknown, quantityScale: unknown): quantityScale is number {
  if (!isNonEmptyString(unitCode) || !Number.isInteger(quantityScale)) return false;
  const scale = quantityScale as number;
  if (scale < 0 || scale > 3) return false;
  const u = unitCode.trim().toLowerCase();
  if (INTEGER_UNITS.has(u)) return scale === 0;
  if (DECIMAL_UNITS.has(u)) return scale === 3;
  return true;
}

export function isCategoryRecord(v: unknown): v is CategoryRecord {
  if (!isRecord(v)) return false;
  return (
    isNonEmptyString(v.categoryId) &&
    isNullableString(v.tenantId) &&
    isNonEmptyString(v.categoryName) &&
    typeof v.status === "string" &&
    CATEGORY_STATUSES.has(v.status)
  );
}

export function isCategoryList(v: unknown): v is CategoryRecord[] {
  return Array.isArray(v) && v.every(isCategoryRecord);
}

function hasConsistentInitialStockFields(v: Record<string, unknown>): boolean {
  const hasType = v.initialStockIntentType !== null && v.initialStockIntentType !== undefined;
  const hasStatus = v.initialStockStatus !== null && v.initialStockStatus !== undefined;
  const hasQty = v.initialQuantity !== null && v.initialQuantity !== undefined;
  // Legacy product created before Product 002: all three fields are null and no voucher/error
  if (!hasType && !hasStatus && !hasQty) {
    return (
      v.initialStockIntentType === null &&
      v.initialStockStatus === null &&
      v.initialQuantity === null &&
      (v.inventoryVoucherId === null || v.inventoryVoucherId === undefined)
    );
  }
  // New/migrated product with intent: all three fields must be present and mutually valid
  if (!hasType || !hasStatus || !hasQty) {
    return false;
  }
  return (
    typeof v.initialStockIntentType === "string" &&
    INITIAL_INTENT_TYPES.has(v.initialStockIntentType) &&
    typeof v.initialStockStatus === "string" &&
    INITIAL_STOCK_STATUSES.has(v.initialStockStatus) &&
    isFiniteNumber(v.initialQuantity) &&
    v.initialQuantity >= 0
  );
}

export function isProductView(v: unknown): v is ProductView {
  if (!isRecord(v)) return false;
  return (
    isNonEmptyString(v.productId) &&
    isNonEmptyString(v.tenantId) &&
    isNonEmptyString(v.sku) &&
    isNonEmptyString(v.productName) &&
    isValidUnitScale(v.unitCode, v.quantityScale) &&
    isFiniteNumber(v.sellingPrice) &&
    typeof v.status === "string" &&
    PRODUCT_STATUSES.has(v.status) &&
    isFiniteNumber(v.version) &&
    hasConsistentInitialStockFields(v)
  );
}

export function isPagedProductResult(v: unknown): v is PagedResult<ProductView> {
  if (!isRecord(v)) return false;
  return (
    Array.isArray(v.items) &&
    v.items.every(isProductView) &&
    isFiniteNumber(v.page) &&
    isFiniteNumber(v.size) &&
    isFiniteNumber(v.totalElements) &&
    isFiniteNumber(v.totalPages)
  );
}

export function isProductDetailView(v: unknown): v is ProductDetailView {
  if (!isRecord(v)) return false;
  return isProductView(v.product) && Array.isArray(v.recentChanges);
}

export function isProductExportList(v: unknown): v is ProductExportRow[] {
  if (!Array.isArray(v)) return false;
  return v.every(
    (row) =>
      isRecord(row) &&
      isNonEmptyString(row.sku) &&
      isNonEmptyString(row.productName) &&
      isNonEmptyString(row.unitCode) &&
      isFiniteNumber(row.sellingPrice) &&
      typeof row.status === "string" &&
      PRODUCT_STATUSES.has(row.status),
  );
}

export function isInitialStockStatusViewFor(
  expectedProductId: string,
  v: unknown,
): v is InitialStockStatusView {
  if (!isRecord(v)) return false;
  return (
    v.productId === expectedProductId &&
    typeof v.intentType === "string" &&
    INITIAL_INTENT_TYPES.has(v.intentType) &&
    typeof v.status === "string" &&
    INITIAL_STOCK_STATUSES.has(v.status) &&
    isFiniteNumber(v.initialQuantity)
  );
}

export function isOperationStatusViewFor(
  expectedOperationType: string,
  expectedRequestKey: string,
  v: unknown,
  expectedResourceId?: string | null,
): v is OperationStatusView {
  if (!isRecord(v)) return false;
  if (
    v.operationType !== expectedOperationType ||
    v.requestKey !== expectedRequestKey ||
    typeof v.status !== "string" ||
    !OP_LOOKUP_STATUSES.has(v.status) ||
    !isNullableString(v.resourceId) ||
    !isNullableString(v.resourceCode) ||
    !isNullableString(v.errorCode) ||
    !isNullableString(v.errorMessage)
  ) {
    return false;
  }
  if (
    v.rejectionClass !== null &&
    v.rejectionClass !== undefined &&
    (typeof v.rejectionClass !== "string" || !REJECTION_CLASSES.has(v.rejectionClass))
  ) {
    return false;
  }
  if (v.status === "FAILED" && v.rejectionClass === undefined) {
    return false;
  }
  if (v.status === "SUCCEEDED") {
    if (
      expectedOperationType === "STOCK_IN" ||
      expectedOperationType === "STOCK_OUT"
    ) {
      if (!isNonEmptyString(v.resourceId) || !isNonEmptyString(v.resourceCode)) {
        return false;
      }
    } else if (expectedOperationType === "RETRY_INITIAL_STOCK") {
      if (!isNonEmptyString(v.resourceId) || v.initialStockStatus !== "SUCCEEDED") {
        return false;
      }
    } else {
      if (!isNonEmptyString(v.resourceId)) {
        return false;
      }
    }
    if (
      expectedResourceId &&
      (expectedOperationType === "UPDATE_PRODUCT" ||
        expectedOperationType === "CHANGE_PRODUCT_STATUS" ||
        expectedOperationType === "UPDATE_CATEGORY" ||
        expectedOperationType === "UPDATE_THRESHOLD" ||
        expectedOperationType === "RETRY_INITIAL_STOCK" ||
        expectedOperationType === "OPEN_COUNT_SESSION" ||
        expectedOperationType === "EXTEND_COUNT_SESSION" ||
        expectedOperationType === "CANCEL_COUNT_SESSION" ||
        expectedOperationType === "APPROVE_ADJUSTMENT" ||
        expectedOperationType === "REJECT_ADJUSTMENT" ||
        expectedOperationType === "WITHDRAW_ADJUSTMENT") &&
      v.resourceId !== expectedResourceId
    ) {
      return false;
    }
  }
  return true;
}

export function isInventoryBalanceView(v: unknown): v is InventoryBalanceView {
  if (!isRecord(v)) return false;
  if (
    !isNonEmptyString(v.productId) ||
    !isNonEmptyString(v.sku) ||
    !isNonEmptyString(v.productName) ||
    !isValidUnitScale(v.unitCode, v.quantityScale) ||
    typeof v.productStatus !== "string" ||
    !PRODUCT_STATUSES.has(v.productStatus) ||
    typeof v.balanceInitialized !== "boolean" ||
    typeof v.isUnderThreshold !== "boolean" ||
    typeof v.activeCountLocked !== "boolean" ||
    (v.hasPendingNegativeAdjustment !== undefined && typeof v.hasPendingNegativeAdjustment !== "boolean")
  ) {
    return false;
  }

  const scale = v.quantityScale;
  const minimumValid =
    v.minimumQuantity === null ||
    (isFiniteNumber(v.minimumQuantity) &&
      v.minimumQuantity >= 0 &&
      toScaledInt(v.minimumQuantity, scale) !== null);
  if (!minimumValid) return false;

  if (!v.balanceInitialized) {
    return (
      v.onHandQuantity === null &&
      v.reservedQuantity === null &&
      v.availableQuantity === null &&
      v.stockStatus === null
    );
  }

  if (
    !isFiniteNumber(v.onHandQuantity) ||
    !isFiniteNumber(v.reservedQuantity) ||
    !isFiniteNumber(v.availableQuantity) ||
    typeof v.stockStatus !== "string" ||
    !STOCK_STATUSES.has(v.stockStatus)
  ) {
    return false;
  }

  const sInt = toScaledInt(v.onHandQuantity, scale);
  const rInt = toScaledInt(v.reservedQuantity, scale);
  const aInt = toScaledInt(v.availableQuantity, scale);
  if (sInt === null || rInt === null || aInt === null) return false;
  if (sInt < 0 || rInt < 0 || aInt < 0 || sInt < rInt || aInt !== sInt - rInt) {
    return false;
  }
  return true;
}

export function isBalanceListResponse(v: unknown): v is BalanceListResponse {
  if (!isRecord(v)) return false;
  return (
    Array.isArray(v.items) &&
    v.items.every(isInventoryBalanceView) &&
    isFiniteNumber(v.page) &&
    isFiniteNumber(v.size) &&
    isFiniteNumber(v.totalElements) &&
    isFiniteNumber(v.totalPages) &&
    isNonEmptyString(v.fetchedAt)
  );
}

function isVoucherLineResult(v: unknown): v is VoucherLineResult {
  if (!isRecord(v)) return false;
  return (
    isNonEmptyString(v.transactionId) &&
    isNonEmptyString(v.productId) &&
    isNonEmptyString(v.unitCode) &&
    isFiniteNumber(v.deltaQuantity) &&
    isFiniteNumber(v.beforeOnHand) &&
    isFiniteNumber(v.afterOnHand) &&
    isFiniteNumber(v.beforeReserved) &&
    isFiniteNumber(v.afterReserved) &&
    isFiniteNumber(v.afterAvailable)
  );
}

export function isVoucherResult(expectedVoucherType: string, v: unknown): v is VoucherResult {
  if (!isRecord(v)) return false;
  return (
    isNonEmptyString(v.voucherId) &&
    isNonEmptyString(v.voucherCode) &&
    v.voucherType === expectedVoucherType &&
    isNonEmptyString(v.reasonCode) &&
    Array.isArray(v.lines) &&
    v.lines.length > 0 &&
    v.lines.every(isVoucherLineResult)
  );
}

export function isLedgerEntryView(v: unknown): v is LedgerEntryView {
  if (!isRecord(v)) return false;
  return (
    isNonEmptyString(v.transactionId) &&
    isNonEmptyString(v.productId) &&
    isNonEmptyString(v.movementType) &&
    isFiniteNumber(v.deltaQuantity) &&
    isFiniteNumber(v.beforeOnHand) &&
    isFiniteNumber(v.afterOnHand) &&
    isNonEmptyString(v.unitCode) &&
    isFiniteNumber(v.quantityScale) &&
    typeof v.isInitialStock === "boolean" &&
    typeof v.canCompensate === "boolean" &&
    (v.actorUserId === null || isNonEmptyString(v.actorUserId)) &&
    (v.sourceService === undefined || v.sourceService === null || isNonEmptyString(v.sourceService)) &&
    isNonEmptyString(v.createdAt)
  );
}

export function isPagedLedgerView(v: unknown): v is PagedLedgerView {
  if (!isRecord(v)) return false;
  return (
    Array.isArray(v.items) &&
    v.items.every(isLedgerEntryView) &&
    isFiniteNumber(v.page) &&
    isFiniteNumber(v.size) &&
    isFiniteNumber(v.totalElements) &&
    isFiniteNumber(v.totalPages)
  );
}

export function isCompensateResultFor(
  expectedOriginalTransactionId: string,
  v: unknown,
): v is CompensateResult {
  if (!isRecord(v)) return false;
  return (
    isNonEmptyString(v.compensationTransactionId) &&
    v.originalTransactionId === expectedOriginalTransactionId &&
    isNonEmptyString(v.productId) &&
    isNonEmptyString(v.movementType) &&
    isFiniteNumber(v.deltaQuantity) &&
    isFiniteNumber(v.beforeOnHand) &&
    isFiniteNumber(v.afterOnHand) &&
    isFiniteNumber(v.beforeReserved) &&
    isFiniteNumber(v.afterReserved) &&
    isFiniteNumber(v.afterAvailable) &&
    isNonEmptyString(v.unitCode) &&
    isNonEmptyString(v.reasonCode) &&
    isNonEmptyString(v.reasonDetail)
  );
}

export function isAlertView(v: unknown): v is AlertView {
  if (!isRecord(v)) return false;
  return (
    isNonEmptyString(v.alertId) &&
    isNonEmptyString(v.alertType) &&
    isNonEmptyString(v.referenceType) &&
    isNonEmptyString(v.referenceId) &&
    isNonEmptyString(v.title) &&
    isNonEmptyString(v.createdAt) &&
    typeof v.status === "string"
  );
}

export function isPollAlertsResponse(v: unknown): v is PollAlertsResponse {
  if (!isRecord(v)) return false;
  return (
    Array.isArray(v.items) &&
    v.items.every(isAlertView) &&
    isFiniteNumber(v.unacknowledgedCount) &&
    isFiniteNumber(v.page) &&
    isFiniteNumber(v.size) &&
    isFiniteNumber(v.totalElements) &&
    isFiniteNumber(v.totalPages)
  );
}

const COUNT_SESSION_STATUSES = new Set(["OPEN", "COMPLETED", "CANCELLED", "EXPIRED"]);
const ADJUSTMENT_STATUSES = new Set(["PENDING", "APPROVED", "REJECTED", "WITHDRAWN"]);
const DISCREPANCY_REASON_CODES = new Set([
  "DAMAGED",
  "LOST",
  "UNRECORDED_SALE",
  "WRONG_RECORD",
  "UNKNOWN",
  "OTHER",
]);
const ALLOWED_APPROVAL_BLOCKED_REASONS = new Set([
  "NO_OTHER_OWNER_APPROVER",
  "APPROVER_VERIFICATION_UNAVAILABLE",
]);
const MAX_COUNT_SESSION_DURATION_MS = 35 * 60 * 1000;

function isSameScaledDecimal(a: number, b: number): boolean {
  if (!Number.isFinite(a) || !Number.isFinite(b)) return false;
  return Math.round(a * 1000) === Math.round(b * 1000);
}

function hasNullableProductMeta(v: Record<string, unknown>): boolean {
  const allNull =
    v.sku === null &&
    v.productName === null &&
    v.unitCode === null &&
    v.quantityScale === null;
  if (allNull) {
    return true;
  }
  const skuOk = v.sku === null || isNonEmptyString(v.sku);
  const nameOk = v.productName === null || isNonEmptyString(v.productName);
  const unitOk =
    (v.unitCode === null && v.quantityScale === null) ||
    isValidUnitScale(v.unitCode, v.quantityScale);
  return skuOk && nameOk && unitOk;
}

export function isCountSessionView(
  v: unknown,
  expected?: {
    sessionId?: string;
    productId?: string;
    status?: string;
    extensionCount?: number;
    minExtensionCount?: number;
  },
): v is CountSessionView {
  if (!isRecord(v)) return false;
  if (
    !isNonEmptyString(v.sessionId) ||
    !isNonEmptyString(v.productId) ||
    typeof v.status !== "string" ||
    !COUNT_SESSION_STATUSES.has(v.status) ||
    !isNonEmptyString(v.openedAt) ||
    !isNonEmptyString(v.expiresAt) ||
    typeof v.extensionCount !== "number" ||
    !Number.isInteger(v.extensionCount) ||
    v.extensionCount < 0 ||
    v.extensionCount > 2 ||
    typeof v.maxExtensions !== "number" ||
    !Number.isInteger(v.maxExtensions) ||
    v.maxExtensions < 1 ||
    v.maxExtensions > 2 ||
    v.extensionCount > v.maxExtensions ||
    !isNullableString(v.recountOfAdjustmentId) ||
    !isNullableString(v.recountOfCountId) ||
    !isNullableString(v.sourceIncidentId) ||
    typeof v.resumedExisting !== "boolean"
  ) {
    return false;
  }
  const openedMs = Date.parse(v.openedAt);
  const expiresMs = Date.parse(v.expiresAt);
  if (
    !Number.isFinite(openedMs) ||
    !Number.isFinite(expiresMs) ||
    expiresMs <= openedMs ||
    expiresMs - openedMs > MAX_COUNT_SESSION_DURATION_MS
  ) {
    return false;
  }
  if (expected?.sessionId && v.sessionId !== expected.sessionId) return false;
  if (expected?.productId && v.productId !== expected.productId) return false;
  if (expected?.status && v.status !== expected.status) return false;
  if (expected?.extensionCount !== undefined && v.extensionCount !== expected.extensionCount) {
    return false;
  }
  if (expected?.minExtensionCount !== undefined && v.extensionCount < expected.minExtensionCount) {
    return false;
  }
  return true;
}

export function isActiveSessionResponse(v: unknown): v is ActiveSessionResponse {
  if (!isRecord(v)) return false;
  const serverNowOk =
    v.serverNow === undefined ||
    v.serverNow === null ||
    (typeof v.serverNow === "string" && Number.isFinite(Date.parse(v.serverNow)));
  return (
    serverNowOk &&
    (v.activeSession === null ||
      isCountSessionView(v.activeSession, { status: "OPEN" }))
  );
}

export function isCountPreviewResult(
  v: unknown,
  expectedActualQuantity?: number,
): v is CountPreviewResult {
  if (!isRecord(v)) return false;
  if (
    !isFiniteNumber(v.cutoffSystemQuantity) ||
    v.cutoffSystemQuantity < 0 ||
    !isFiniteNumber(v.actualQuantity) ||
    v.actualQuantity < 0 ||
    !isFiniteNumber(v.deltaQuantity) ||
    typeof v.reasonRequired !== "boolean"
  ) {
    return false;
  }
  if (
    expectedActualQuantity !== undefined &&
    !isSameScaledDecimal(v.actualQuantity, expectedActualQuantity)
  ) {
    return false;
  }
  if (!isSameScaledDecimal(v.actualQuantity - v.cutoffSystemQuantity, v.deltaQuantity)) {
    return false;
  }
  const expectedReasonRequired = !isSameScaledDecimal(v.deltaQuantity, 0);
  return v.reasonRequired === expectedReasonRequired;
}

export function isCountSubmissionResult(
  v: unknown,
  expectedOrSessionId?:
    | string
    | { sessionId?: string; productId?: string; actualQuantity?: number },
  expectedProductId?: string,
): v is CountSubmissionResult {
  if (!isRecord(v)) return false;
  const expected =
    typeof expectedOrSessionId === "string"
      ? { sessionId: expectedOrSessionId, productId: expectedProductId }
      : expectedOrSessionId;

  const reasonOk =
    v.reasonCode === null ||
    (typeof v.reasonCode === "string" && DISCREPANCY_REASON_CODES.has(v.reasonCode));
  const adjStatusOk =
    v.adjustmentStatus === null ||
    (typeof v.adjustmentStatus === "string" && ADJUSTMENT_STATUSES.has(v.adjustmentStatus));
  if (
    !isNonEmptyString(v.countId) ||
    !isNonEmptyString(v.sessionId) ||
    !isNonEmptyString(v.productId) ||
    v.sessionStatus !== "COMPLETED" ||
    !isFiniteNumber(v.systemQuantity) ||
    v.systemQuantity < 0 ||
    !isFiniteNumber(v.actualQuantity) ||
    v.actualQuantity < 0 ||
    !isFiniteNumber(v.deltaQuantity) ||
    !reasonOk ||
    !isNullableString(v.note) ||
    !isNullableString(v.adjustmentId) ||
    !adjStatusOk ||
    !isNullableString(v.approvalBlockedReason) ||
    !isNullableString(v.recountOfCountId) ||
    !isNullableString(v.recountOfAdjustmentId) ||
    !isNullableString(v.sourceIncidentId) ||
    !isNonEmptyString(v.countedAt) ||
    !Number.isFinite(Date.parse(v.countedAt)) ||
    typeof v.newlySubmitted !== "boolean"
  ) {
    return false;
  }
  if (expected?.sessionId && v.sessionId !== expected.sessionId) return false;
  if (expected?.productId && v.productId !== expected.productId) return false;
  if (
    expected?.actualQuantity !== undefined &&
    !isSameScaledDecimal(v.actualQuantity, expected.actualQuantity)
  ) {
    return false;
  }
  if (!isSameScaledDecimal(v.actualQuantity - v.systemQuantity, v.deltaQuantity)) {
    return false;
  }
  if (isSameScaledDecimal(v.deltaQuantity, 0)) {
    return (
      v.reasonCode === null &&
      v.note === null &&
      v.adjustmentId === null &&
      v.adjustmentStatus === null &&
      v.approvalBlockedReason === null
    );
  }
  if (typeof v.reasonCode !== "string" || !DISCREPANCY_REASON_CODES.has(v.reasonCode)) {
    return false;
  }
  if (v.reasonCode === "OTHER" && !isNonEmptyString(v.note)) {
    return false;
  }
  const createdPending =
    isNonEmptyString(v.adjustmentId) &&
    v.adjustmentStatus === "PENDING" &&
    v.approvalBlockedReason === null;
  const blockedWithoutAdj =
    v.adjustmentId === null &&
    v.adjustmentStatus === null &&
    typeof v.approvalBlockedReason === "string" &&
    ALLOWED_APPROVAL_BLOCKED_REASONS.has(v.approvalBlockedReason);
  return createdPending || blockedWithoutAdj;
}

export function isCountSessionHistoryView(v: unknown): v is CountSessionHistoryView {
  if (!isRecord(v)) return false;
  if (
    !isNonEmptyString(v.sessionId) ||
    !isNonEmptyString(v.productId) ||
    !hasNullableProductMeta(v) ||
    typeof v.status !== "string" ||
    !COUNT_SESSION_STATUSES.has(v.status) ||
    !isNonEmptyString(v.openedAt) ||
    !isNonEmptyString(v.expiresAt) ||
    typeof v.extensionCount !== "number" ||
    typeof v.maxExtensions !== "number" ||
    !isNonEmptyString(v.countedBy)
  ) {
    return false;
  }
  if (v.status === "COMPLETED") {
    const reasonOk =
      v.reasonCode === null ||
      (typeof v.reasonCode === "string" && DISCREPANCY_REASON_CODES.has(v.reasonCode));
    const adjStatusOk =
      v.adjustmentStatus === null ||
      (typeof v.adjustmentStatus === "string" && ADJUSTMENT_STATUSES.has(v.adjustmentStatus));
    return (
      isNonEmptyString(v.countId) &&
      isFiniteNumber(v.systemQuantity) &&
      isFiniteNumber(v.actualQuantity) &&
      isFiniteNumber(v.deltaQuantity) &&
      reasonOk &&
      adjStatusOk
    );
  }
  // Blind privacy: non-COMPLETED sessions must never expose systemQuantity/actualQuantity/deltaQuantity
  return (
    v.countId === null &&
    v.systemQuantity === null &&
    v.actualQuantity === null &&
    v.deltaQuantity === null &&
    v.adjustmentId === null
  );
}

export function isPagedSessionsView(v: unknown): v is PagedSessionsView {
  if (!isRecord(v)) return false;
  return (
    Array.isArray(v.items) &&
    v.items.every(isCountSessionHistoryView) &&
    isFiniteNumber(v.page) &&
    isFiniteNumber(v.size) &&
    isFiniteNumber(v.totalElements) &&
    isFiniteNumber(v.totalPages)
  );
}

export function isAdjustmentHistoryView(v: unknown): v is AdjustmentHistoryView {
  if (!isRecord(v)) return false;
  const reasonOk =
    v.reasonCode === null ||
    (typeof v.reasonCode === "string" && DISCREPANCY_REASON_CODES.has(v.reasonCode));
  const balancesAllNull =
    v.currentOnHand === null && v.currentReserved === null && v.projectedOnHand === null;
  const balancesAllNumbers =
    isFiniteNumber(v.currentOnHand) &&
    v.currentOnHand >= 0 &&
    isFiniteNumber(v.currentReserved) &&
    v.currentReserved >= 0 &&
    isFiniteNumber(v.projectedOnHand) &&
    isFiniteNumber(v.deltaQuantity) &&
    isSameScaledDecimal(v.currentOnHand + v.deltaQuantity, v.projectedOnHand);
  if (!balancesAllNull && !balancesAllNumbers) {
    return false;
  }
  return (
    isNonEmptyString(v.adjustmentId) &&
    isNonEmptyString(v.countId) &&
    isNonEmptyString(v.sessionId) &&
    isNonEmptyString(v.productId) &&
    hasNullableProductMeta(v) &&
    typeof v.status === "string" &&
    ADJUSTMENT_STATUSES.has(v.status) &&
    isNonEmptyString(v.requestedBy) &&
    isNullableString(v.decidedBy) &&
    isNullableString(v.decisionReason) &&
    isNullableString(v.withdrawReason) &&
    isNullableString(v.approvedLedgerTxId) &&
    isNullableString(v.decidedAt) &&
    isNullableString(v.withdrawnAt) &&
    isNonEmptyString(v.createdAt) &&
    typeof v.isOverdue === "boolean" &&
    isFiniteNumber(v.pendingHours) &&
    v.pendingHours >= 0 &&
    isFiniteNumber(v.systemQuantity) &&
    isFiniteNumber(v.actualQuantity) &&
    isFiniteNumber(v.deltaQuantity) &&
    reasonOk &&
    isNullableString(v.note) &&
    isNonEmptyString(v.countedAt) &&
    isNullableString(v.recountOfAdjustmentId) &&
    isNullableString(v.recountOfCountId) &&
    isNullableString(v.sourceIncidentId) &&
    typeof v.canApprove === "boolean" &&
    typeof v.canWithdraw === "boolean"
  );
}

export function isPagedAdjustmentsView(v: unknown): v is PagedAdjustmentsView {
  if (!isRecord(v)) return false;
  return (
    Array.isArray(v.items) &&
    v.items.every(isAdjustmentHistoryView) &&
    isFiniteNumber(v.page) &&
    isFiniteNumber(v.size) &&
    isFiniteNumber(v.totalElements) &&
    isFiniteNumber(v.totalPages)
  );
}

export function isAdjustmentDecisionResult(
  v: unknown,
  expectedStatus?: "APPROVED" | "REJECTED" | "WITHDRAWN",
  expectedAdjustmentId?: string,
): v is AdjustmentDecisionResult {
  if (!isRecord(v)) return false;
  if (
    !isNonEmptyString(v.adjustmentId) ||
    !isNonEmptyString(v.countId) ||
    !isNonEmptyString(v.productId) ||
    typeof v.status !== "string" ||
    !isFiniteNumber(v.deltaQuantity) ||
    typeof v.replayed !== "boolean"
  ) {
    return false;
  }
  if (expectedAdjustmentId && v.adjustmentId !== expectedAdjustmentId) {
    return false;
  }
  if (expectedStatus && v.status !== expectedStatus) {
    return false;
  }
  if (v.status === "APPROVED") {
    return (
      isNonEmptyString(v.transactionId) &&
      isFiniteNumber(v.onHandBefore) &&
      v.onHandBefore >= 0 &&
      isFiniteNumber(v.onHandAfter) &&
      v.onHandAfter >= 0 &&
      isFiniteNumber(v.reservedAfter) &&
      v.reservedAfter >= 0 &&
      v.onHandAfter >= v.reservedAfter &&
      isSameScaledDecimal(v.onHandBefore + v.deltaQuantity, v.onHandAfter) &&
      v.decisionReason === null &&
      v.withdrawReason === null &&
      isNonEmptyString(v.decidedAt) &&
      v.withdrawnAt === null
    );
  }
  if (v.status === "REJECTED") {
    return (
      v.transactionId === null &&
      v.onHandBefore === null &&
      v.onHandAfter === null &&
      v.reservedAfter === null &&
      isNonEmptyString(v.decisionReason) &&
      v.withdrawReason === null &&
      isNonEmptyString(v.decidedAt) &&
      v.withdrawnAt === null
    );
  }
  if (v.status === "WITHDRAWN") {
    return (
      v.transactionId === null &&
      v.onHandBefore === null &&
      v.onHandAfter === null &&
      v.reservedAfter === null &&
      v.decisionReason === null &&
      isNonEmptyString(v.withdrawReason) &&
      v.decidedAt === null &&
      isNonEmptyString(v.withdrawnAt)
    );
  }
  return false;
}

const RESERVATION_STATUSES = new Set(["ACTIVE", "COMMITTED", "RELEASED", "EXPIRED"]);
const PRICE_VERIFICATION_STATUSES = new Set([
  "PENDING_POST_CHECK",
  "VERIFIED",
  "PRICE_MISMATCH_RELEASED",
]);
const RESERVATION_HISTORY_ACTIONS = new Set([
  "RESERVE",
  "RELEASE",
  "COMMIT",
  "EXPIRE",
  "RECONCILE",
]);
const FORBIDDEN_RESERVATION_PRIVACY_KEYS = new Set([
  "customer",
  "customerId",
  "customerName",
  "phone",
  "customerPhone",
  "amount",
  "totalAmount",
  "paymentId",
  "sellingPrice",
]);

function hasForbiddenReservationPrivacyFields(obj: Record<string, unknown>): boolean {
  for (const k of Object.keys(obj)) {
    if (FORBIDDEN_RESERVATION_PRIVACY_KEYS.has(k)) {
      return true;
    }
  }
  return false;
}

export function isActiveReservationLine(v: unknown): v is ActiveReservationLine {
  if (!isRecord(v) || hasForbiddenReservationPrivacyFields(v)) return false;
  return (
    isNonEmptyString(v.reservationId) &&
    isNonEmptyString(v.orderId) &&
    isFiniteNumber(v.quantity) &&
    v.quantity > 0 &&
    isNonEmptyString(v.reservedAt) &&
    isNonEmptyString(v.expiresAt) &&
    typeof v.status === "string" &&
    RESERVATION_STATUSES.has(v.status) &&
    typeof v.priceVerificationStatus === "string" &&
    PRICE_VERIFICATION_STATUSES.has(v.priceVerificationStatus) &&
    typeof v.requiresReconciliation === "boolean"
  );
}

export function isProductReservationsView(
  v: unknown,
  expectedProductId?: string,
): v is ProductReservationsView {
  if (!isRecord(v) || hasForbiddenReservationPrivacyFields(v)) return false;
  if (
    !isNonEmptyString(v.productId) ||
    !isFiniteNumber(v.reservedTotal) ||
    v.reservedTotal < 0 ||
    !isNonEmptyString(v.snapshotAt) ||
    !Array.isArray(v.lines) ||
    !v.lines.every(isActiveReservationLine)
  ) {
    return false;
  }
  if (expectedProductId && v.productId !== expectedProductId) {
    return false;
  }
  const lineSum = v.lines.reduce((acc, item) => acc + item.quantity, 0);
  return isSameScaledDecimal(lineSum, v.reservedTotal);
}

export function isReservationHistoryItem(v: unknown): v is ReservationHistoryItem {
  if (!isRecord(v)) return false;
  return (
    isNonEmptyString(v.historyId) &&
    isNonEmptyString(v.reservationId) &&
    isNonEmptyString(v.orderId) &&
    isNonEmptyString(v.productId) &&
    isNullableString(v.sku) &&
    isNullableString(v.productName) &&
    isNullableString(v.unitCode) &&
    (v.quantityScale === null ||
      (typeof v.quantityScale === "number" &&
        Number.isInteger(v.quantityScale) &&
        v.quantityScale >= 0 &&
        v.quantityScale <= 3)) &&
    typeof v.action === "string" &&
    RESERVATION_HISTORY_ACTIONS.has(v.action) &&
    isFiniteNumber(v.quantityDelta) &&
    isFiniteNumber(v.reservedBefore) &&
    v.reservedBefore >= 0 &&
    isFiniteNumber(v.reservedAfter) &&
    v.reservedAfter >= 0 &&
    isSameScaledDecimal(v.reservedBefore + v.quantityDelta, v.reservedAfter) &&
    isNullableString(v.actorUserId) &&
    isNullableString(v.sourceService) &&
    isNullableString(v.reason) &&
    isNonEmptyString(v.occurredAt)
  );
}

export function isReservationHistoryPage(v: unknown): v is ReservationHistoryPage {
  if (!isRecord(v)) return false;
  return (
    Array.isArray(v.items) &&
    v.items.every(isReservationHistoryItem) &&
    isFiniteNumber(v.page) &&
    isFiniteNumber(v.size) &&
    isFiniteNumber(v.totalElements) &&
    isFiniteNumber(v.totalPages)
  );
}

export function isReconciliationItemView(v: unknown): v is ReconciliationItemView {
  if (!isRecord(v)) return false;
  return (
    isNonEmptyString(v.reservationId) &&
    isNonEmptyString(v.orderId) &&
    typeof v.status === "string" &&
    RESERVATION_STATUSES.has(v.status) &&
    typeof v.priceVerificationStatus === "string" &&
    PRICE_VERIFICATION_STATUSES.has(v.priceVerificationStatus) &&
    typeof v.requiresReconciliation === "boolean" &&
    isNonEmptyString(v.expiresAt) &&
    isNullableString(v.lastReconciliationAt) &&
    isNullableString(v.nextReconciliationAt) &&
    isFiniteNumber(v.reconciliationAttempts) &&
    v.reconciliationAttempts >= 0 &&
    isNullableString(v.reconciliationAlertedAt) &&
    isNullableString(v.lastOutcome) &&
    isNullableString(v.lastDetail) &&
    isNullableString(v.lastCheckedAt) &&
    typeof v.canManualRecheck === "boolean"
  );
}

export function isReconciliationQueuePage(v: unknown): v is ReconciliationQueuePage {
  if (!isRecord(v)) return false;
  return (
    Array.isArray(v.items) &&
    v.items.every(isReconciliationItemView) &&
    isFiniteNumber(v.page) &&
    isFiniteNumber(v.size) &&
    isFiniteNumber(v.totalElements) &&
    isFiniteNumber(v.totalPages)
  );
}

export function isRecheckResult(
  v: unknown,
  expectedReservationId?: string,
): v is RecheckResult {
  if (!isRecord(v)) return false;
  if (
    !isNonEmptyString(v.reconciliationId) ||
    !isNonEmptyString(v.reservationId) ||
    !isNonEmptyString(v.orderId) ||
    typeof v.reservationStatus !== "string" ||
    !RESERVATION_STATUSES.has(v.reservationStatus) ||
    typeof v.requiresReconciliation !== "boolean" ||
    !isNonEmptyString(v.outcome) ||
    !isNullableString(v.detail) ||
    !isNonEmptyString(v.occurredAt)
  ) {
    return false;
  }
  if (expectedReservationId && v.reservationId !== expectedReservationId) {
    return false;
  }
  return true;
}
