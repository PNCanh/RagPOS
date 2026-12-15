import type {
  AlertView,
  BalanceListResponse,
  CategoryRecord,
  CompensateResult,
  InitialStockStatusView,
  InventoryBalanceView,
  LedgerEntryView,
  OperationStatusView,
  PagedLedgerView,
  PagedResult,
  PollAlertsResponse,
  ProductDetailView,
  ProductExportRow,
  ProductView,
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
        expectedOperationType === "RETRY_INITIAL_STOCK") &&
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
    typeof v.activeCountLocked !== "boolean"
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
