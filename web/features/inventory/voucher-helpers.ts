import type {
  InventoryBalanceView,
  LineErrorDto,
  StockInReasonCode,
  StockOutReasonCode,
} from "../../types/product-inventory.ts";
import { DISCREPANCY_REASONS } from "./count-helpers.ts";
import { validateQuantityByScale } from "../products/validation.ts";

export interface DraftVoucherLine {
  product: InventoryBalanceView;
  quantityText: string;
}

export type ScanLineAction =
  | "added_integer"
  | "incremented"
  | "focused_decimal"
  | "locked";

export interface ApplyScanResult {
  lines: DraftVoucherLine[];
  focusProductId: string | null;
  action: ScanLineAction;
  error?: string;
}

export const STOCK_IN_REASONS: readonly { code: StockInReasonCode; label: string }[] = [
  { code: "NEW_PURCHASE", label: "Nhập hàng mới" },
  { code: "REPLENISHMENT", label: "Bổ sung hàng" },
  { code: "GIFT_RECEIVED", label: "Quà tặng / hàng khuyến mãi" },
  { code: "OTHER", label: "Khác (bắt buộc mô tả)" },
];

export const STOCK_OUT_REASONS: readonly {
  code: StockOutReasonCode;
  label: string;
  triggersOwnerAlert: boolean;
}[] = [
  { code: "DAMAGED", label: "Hư hỏng / đổ vỡ (cảnh báo Chủ hộ)", triggersOwnerAlert: true },
  { code: "LOSS", label: "Mất mát / thất thoát (cảnh báo Chủ hộ)", triggersOwnerAlert: true },
  { code: "EXPIRED", label: "Hết hạn sử dụng", triggersOwnerAlert: false },
  { code: "INTERNAL_USE", label: "Sử dụng nội bộ", triggersOwnerAlert: false },
  { code: "GIFT", label: "Biếu tặng", triggersOwnerAlert: false },
  { code: "RETURN_TO_SUPPLIER", label: "Trả nhà cung cấp", triggersOwnerAlert: false },
  { code: "OTHER", label: "Khác (bắt buộc mô tả)", triggersOwnerAlert: false },
];

export const COMPENSATE_REASON_LABELS: Record<string, string> = {
  QTY_TYPO: "Nhập sai số lượng",
  WRONG_VOUCHER_LINE: "Nhầm mặt hàng trên phiếu",
  CORRECTION: "Hiệu chỉnh số liệu nhập/xuất",
  OTHER: "Lý do khác",
};

export function reasonLabel(code?: string | null) {
  if (!code) return "—";
  if (code === "INITIAL_STOCK") return "Tồn ban đầu";
  if (code === "OTHER") return "Khác";
  return [...STOCK_IN_REASONS, ...STOCK_OUT_REASONS, ...DISCREPANCY_REASONS]
    .find(item => item.code === code)?.label ?? COMPENSATE_REASON_LABELS[code] ?? "Lý do khác";
}

export function referenceLabel(code?: string | null) {
  const labels: Record<string, string> = {
    ORDER: "Đơn hàng", VOUCHER: "Phiếu kho", ADJUSTMENT: "Điều chỉnh kiểm kê",
    RETURN_RECEIPT_ITEM: "Dòng nhận trả", RESERVATION: "Giữ hàng", STOCK_RESERVATION: "Giữ hàng",
    STOCK_VOUCHER: "Phiếu kho", PRODUCT: "Sản phẩm",
  };
  return code ? labels[code] ?? "Tham chiếu khác" : "—";
}

export function reservationLabel(code: string) {
  const labels: Record<string, string> = {
    ACTIVE: "Đang giữ", EXPIRED: "Đã hết hạn", RELEASED: "Đã nhả giữ", COMMITTED: "Đã xuất bán",
  };
  return labels[code] ?? "Chưa rõ trạng thái";
}

function roundByScale(value: number, scale: number): number {
  const factor = Math.pow(10, Math.max(0, scale));
  return Math.round(value * factor) / factor;
}

/**
 * K14 / D5-05 compliant barcode/line addition:
 * - Integer unit (`quantityScale === 0`): adds "1" on first scan, increments +1 on repeat scan.
 * - Decimal unit (`kg` / `lit`, `quantityScale > 0`): adds empty `""` on first add and focuses quantity input;
 *   never overwrites or auto-increments an already typed decimal quantity on repeat scan.
 */
export function applyScannedProductToLines(
  lines: DraftVoucherLine[],
  product: InventoryBalanceView,
): ApplyScanResult {
  if (product.activeCountLocked) {
    return {
      lines,
      focusProductId: null,
      action: "locked",
      error: `Sản phẩm ${product.sku} đang được kiểm kê, không thể nhập hoặc xuất.`,
    };
  }

  const idx = lines.findIndex((l) => l.product.productId === product.productId);
  if (product.quantityScale > 0) {
    if (idx >= 0) {
      return {
        lines,
        focusProductId: product.productId,
        action: "focused_decimal",
      };
    }
    return {
      lines: [...lines, { product, quantityText: "" }],
      focusProductId: product.productId,
      action: "focused_decimal",
    };
  }

  if (idx >= 0) {
    const existing = lines[idx];
    const currentVal = Number(existing.quantityText || "0");
    const nextVal = Number.isFinite(currentVal) ? Math.round(currentVal + 1) : 1;
    const nextLines = [...lines];
    nextLines[idx] = { ...existing, quantityText: String(nextVal) };
    return {
      lines: nextLines,
      focusProductId: product.productId,
      action: "incremented",
    };
  }

  return {
    lines: [...lines, { product, quantityText: "1" }],
    focusProductId: product.productId,
    action: "added_integer",
  };
}

/**
 * Preserved helper for explicit integer increment tests & non-decimal merges.
 */
export function mergeProductIntoDraftLines(
  lines: DraftVoucherLine[],
  product: InventoryBalanceView,
  increment = 1,
): { lines: DraftVoucherLine[]; error?: string } {
  if (product.activeCountLocked) {
    return {
      lines,
      error: `Sản phẩm ${product.sku} đang được kiểm kê, không thể nhập hoặc xuất.`,
    };
  }

  if (product.quantityScale > 0) {
    const res = applyScannedProductToLines(lines, product);
    return { lines: res.lines, error: res.error };
  }

  const idx = lines.findIndex((l) => l.product.productId === product.productId);
  if (idx >= 0) {
    const existing = lines[idx];
    const currentVal = Number(existing.quantityText || "0");
    const nextVal = Number.isFinite(currentVal) ? currentVal + increment : increment;
    const nextLines = [...lines];
    nextLines[idx] = { ...existing, quantityText: String(Math.round(nextVal)) };
    return { lines: nextLines };
  }

  return {
    lines: [...lines, { product, quantityText: String(Math.round(increment)) }],
  };
}

export function validateVoucherDraft({
  mode,
  reasonCode,
  reasonDetail,
  lines,
}: {
  mode: "stock-in" | "stock-out";
  reasonCode: string;
  reasonDetail: string;
  lines: DraftVoucherLine[];
}): {
  validLines: { productId: string; quantity: number }[];
  formError?: string;
  lineErrors: Record<string, string>;
} {
  if (!reasonCode.trim()) {
    return { validLines: [], formError: "Vui lòng chọn lý do lập phiếu.", lineErrors: {} };
  }
  if (reasonCode === "OTHER" && !reasonDetail.trim()) {
    return {
      validLines: [],
      formError: "Khi chọn lý do Khác bắt buộc phải nhập mô tả chi tiết.",
      lineErrors: {},
    };
  }
  if (reasonDetail.trim().length > 500) {
    return { validLines: [], formError: "Chi tiết lý do tối đa 500 ký tự.", lineErrors: {} };
  }
  if (lines.length === 0) {
    return { validLines: [], formError: "Cần ít nhất một sản phẩm trong phiếu.", lineErrors: {} };
  }

  const seenProducts = new Set<string>();
  const lineErrors: Record<string, string> = {};
  const validLines: { productId: string; quantity: number }[] = [];

  for (const line of lines) {
    const pid = line.product.productId;
    if (seenProducts.has(pid)) {
      lineErrors[pid] = "Sản phẩm bị trùng dòng trong cùng phiếu.";
      continue;
    }
    seenProducts.add(pid);

    if (line.product.activeCountLocked) {
      lineErrors[pid] = "Sản phẩm đang kiểm kê.";
      continue;
    }
    const qtyRes = validateQuantityByScale(line.quantityText, line.product.quantityScale, {
      allowZero: false,
      label: "Số lượng",
    });
    if (qtyRes.error || qtyRes.value == null) {
      lineErrors[pid] = qtyRes.error ?? "Vui lòng nhập số lượng hợp lệ.";
      continue;
    }
    if (mode === "stock-out") {
      if (
        !line.product.balanceInitialized ||
        line.product.availableQuantity === null ||
        line.product.availableQuantity === undefined
      ) {
        lineErrors[pid] = "Sản phẩm chưa khởi tạo số dư tồn kho; không thể xuất kho.";
        continue;
      }
      if (qtyRes.value > line.product.availableQuantity) {
        lineErrors[pid] = `Vượt quá tồn khả dụng (${line.product.availableQuantity}).`;
        continue;
      }
    }
    validLines.push({ productId: pid, quantity: qtyRes.value });
  }

  return {
    validLines,
    formError: Object.keys(lineErrors).length > 0 ? "Vui lòng kiểm tra các dòng bị lỗi." : undefined,
    lineErrors,
  };
}

export function voucherLineMessage(error: LineErrorDto, line: DraftVoucherLine) {
  if (error.code === "INSUFFICIENT_AVAILABLE_STOCK" && typeof error.availableQuantity === "number") {
    return `${line.product.sku} chỉ còn khả dụng ${error.availableQuantity}, bạn đang yêu cầu xuất ${line.quantityText.trim()}.`;
  }
  return error.message;
}

export function computeProjectedVoucherLine(
  mode: "stock-in" | "stock-out",
  product: InventoryBalanceView,
  quantity: number,
): {
  currentOnHand: number | null;
  currentAvailable: number | null;
  projectedOnHand: number | null;
  projectedAvailable: number | null;
} {
  if (
    !product.balanceInitialized ||
    product.onHandQuantity === null ||
    product.availableQuantity === null
  ) {
    return {
      currentOnHand: null,
      currentAvailable: null,
      projectedOnHand: mode === "stock-in" ? roundByScale(quantity, product.quantityScale) : null,
      projectedAvailable: mode === "stock-in" ? roundByScale(quantity, product.quantityScale) : null,
    };
  }
  if (mode === "stock-out" && quantity > product.availableQuantity) {
    return { currentOnHand: product.onHandQuantity, currentAvailable: product.availableQuantity,
      projectedOnHand: null, projectedAvailable: null };
  }
  const delta = mode === "stock-in" ? quantity : -quantity;
  return {
    currentOnHand: product.onHandQuantity,
    currentAvailable: product.availableQuantity,
    projectedOnHand: roundByScale(product.onHandQuantity + delta, product.quantityScale),
    projectedAvailable: roundByScale(product.availableQuantity + delta, product.quantityScale),
  };
}

export function canShowCompensateAction(
  entry: {
    movementType: string;
    isInitialStock: boolean;
    compensatesTransactionId: string | null;
    compensatedByTransactionId: string | null;
    compensatedByTransactionIds?: string[];
    canCompensate?: boolean;
  },
  isOwner: boolean,
): boolean {
  if (!isOwner) return false;
  if (entry.isInitialStock) return false;
  if (entry.compensatesTransactionId != null) return false;
  if (entry.compensatedByTransactionId != null) return false;
  if ((entry.compensatedByTransactionIds?.length ?? 0) > 0) return false;
  if (entry.movementType !== "STOCK_IN" && entry.movementType !== "STOCK_OUT") return false;
  return entry.canCompensate !== false;
}

export function validateCompensationForm({
  quantityText,
  maxQuantity,
  quantityScale,
  reasonCode,
  reasonDetail,
}: {
  quantityText: string;
  maxQuantity: number;
  quantityScale: number;
  reasonCode: string;
  reasonDetail: string;
}): { quantity?: number; reasonCode?: string; reasonDetail?: string; error?: string } {
  const trimmedCode = reasonCode.trim().toUpperCase();
  if (!trimmedCode) {
    return { error: "Mã lý do bù không được để trống." };
  }
  if (trimmedCode.length > 40) {
    return { error: "Mã lý do bù tối đa 40 ký tự." };
  }
  const trimmedDetail = reasonDetail.trim();
  if (!trimmedDetail) {
    return { error: "Vui lòng nhập lý do chi tiết khi bù giao dịch." };
  }
  if (trimmedDetail.length > 500) {
    return { error: "Chi tiết lý do bù tối đa 500 ký tự." };
  }
  const qtyRes = validateQuantityByScale(quantityText, quantityScale, {
    allowZero: false,
    label: "Số lượng bù",
  });
  if (qtyRes.error || qtyRes.value == null) {
    return { error: qtyRes.error ?? "Số lượng bù không hợp lệ." };
  }
  if (qtyRes.value > Math.abs(maxQuantity)) {
    return {
      error: `Số lượng bù không được vượt quá số lượng gốc (${Math.abs(maxQuantity)}).`,
    };
  }
  return {
    quantity: qtyRes.value,
    reasonCode: trimmedCode,
    reasonDetail: trimmedDetail,
  };
}

export interface ParsedAlertSummary {
  voucherCode?: string;
  totalLines?: number;
  reasonCode?: string;
  reasonDetail?: string;
  sku?: string;
  productName?: string;
  orderId?: string;
  reservationId?: string;
  paymentId?: string;
  reservationStatus?: string;
  expiresAt?: string;
  paidAt?: string;
  detectedAt?: string;
  note?: string;
  humanText: string;
}

export function parseAlertSummary(summaryPayloadJson: string): ParsedAlertSummary {
  if (!summaryPayloadJson || !summaryPayloadJson.trim()) {
    return { humanText: "Không có chi tiết bổ sung." };
  }
  try {
    const parsed = JSON.parse(summaryPayloadJson) as Record<string, unknown>;
    if (!parsed || typeof parsed !== "object") {
      return { humanText: "Cảnh báo hệ thống kho." };
    }
    const parts: string[] = [];
    if (parsed.receipt && typeof parsed.receipt === "object") {
      const receipt = parsed.receipt as Record<string, unknown>;
      const products = parsed.products as Record<string, {productName?: string; unitCode?: string}> | undefined;
      if (Array.isArray(receipt.items)) {
        parts.push("Phiếu " + receipt.receiptId, "Đơn " + receipt.orderId, "Người nhận " + receipt.receivedBy, String(receipt.receivedAt));
        for (const item of receipt.items) {
          if (item && Number(item.damagedQuantity) > 0) {
            const product = products?.[item.returnItemId];
            parts.push([product?.productName ?? item.productId, item.damagedQuantity, product?.unitCode,
              item.damageReasonCode, item.damageReasonDetail].filter(Boolean).join(" "));
          }
        }
      }
    }
    if (parsed.incident && typeof parsed.incident === "object") {
      const incident = parsed.incident as Record<string, unknown>;
      parts.push("Phiếu " + incident.receiptId, "Sự cố " + incident.incidentId, String(incident.description));
    }
    const voucherCode = typeof parsed.voucherCode === "string" ? parsed.voucherCode : undefined;
    const sku = typeof parsed.sku === "string" ? parsed.sku : undefined;
    const productName = typeof parsed.productName === "string" ? parsed.productName : undefined;
    const totalLines = typeof parsed.totalLines === "number" ? parsed.totalLines : undefined;
    const reasonCode = typeof parsed.reasonCode === "string" ? parsed.reasonCode : undefined;
    const reasonDetail = typeof parsed.reasonDetail === "string" ? parsed.reasonDetail : undefined;
    const orderId = typeof parsed.orderId === "string" ? parsed.orderId : undefined;
    const reservationId =
      typeof parsed.reservationId === "string" ? parsed.reservationId : undefined;
    const paymentId = typeof parsed.paymentId === "string" ? parsed.paymentId : undefined;
    const reservationStatus =
      typeof parsed.reservationStatus === "string" ? parsed.reservationStatus : undefined;
    const expiresAt = typeof parsed.expiresAt === "string" ? parsed.expiresAt : undefined;
    const paidAt = typeof parsed.paidAt === "string" ? parsed.paidAt : undefined;
    const detectedAt = typeof parsed.detectedAt === "string" ? parsed.detectedAt : undefined;
    const note = typeof parsed.note === "string" ? parsed.note : undefined;

    if (voucherCode) parts.push(`Phiếu: ${voucherCode}`);
    if (orderId) parts.push(`Đơn hàng: ${orderId}`);
    if (reservationId) parts.push(`Giữ chỗ: ${reservationId}`);
    if (paymentId) parts.push(`Thanh toán: ${paymentId}`);
    if (reservationStatus) parts.push(`Trạng thái: ${reservationLabel(reservationStatus)}`);
    if (sku || productName) parts.push(`Sản phẩm: ${[sku, productName].filter(Boolean).join(" - ")}`);
    if (totalLines !== undefined) parts.push(`Số dòng: ${totalLines}`);
    if (reasonCode) parts.push(`Lý do: ${reasonLabel(reasonCode)}`);
    if (reasonDetail) parts.push(`Chi tiết: ${reasonDetail}`);
    if (expiresAt) parts.push(`Hết hạn giữ: ${expiresAt}`);
    if (paidAt) parts.push(`Thanh toán lúc: ${paidAt}`);
    if (detectedAt && !paidAt) parts.push(`Phát hiện lúc: ${detectedAt}`);
    if (note) parts.push(note);
    if (parts.length === 0) {
      for (const [k, v] of Object.entries(parsed)) {
        if (v !== null && v !== undefined && (typeof v === "string" || typeof v === "number")) {
          parts.push(`${k}: ${v}`);
        }
      }
    }
    return {
      voucherCode,
      totalLines,
      reasonCode,
      reasonDetail,
      sku,
      productName,
      orderId,
      reservationId,
      paymentId,
      reservationStatus,
      expiresAt,
      paidAt,
      detectedAt,
      note,
      humanText: parts.join(" · ") || "Cảnh báo nghiệp vụ kho.",
    };
  } catch {
    return { humanText: "Thông báo cảnh báo kho." };
  }
}
