import type {
  AdjustmentStatus,
  CountSessionStatus,
  DiscrepancyReasonCode,
} from "../../types/product-inventory";

export const DISCREPANCY_REASONS: { code: DiscrepancyReasonCode; label: string }[] = [
  { code: "DAMAGED", label: "Hàng hư hỏng" },
  { code: "LOST", label: "Hàng thất thoát" },
  { code: "UNRECORDED_SALE", label: "Bán hàng chưa ghi nhận" },
  { code: "WRONG_RECORD", label: "Ghi nhận sai số lượng" },
  { code: "UNKNOWN", label: "Chưa xác định nguyên nhân" },
  { code: "OTHER", label: "Khác" },
];

const VALID_REASON_CODES = new Set<string>(DISCREPANCY_REASONS.map((r) => r.code));

export function discrepancyReasonLabel(code: DiscrepancyReasonCode | string | null | undefined): string {
  if (!code) return "Không có";
  const found = DISCREPANCY_REASONS.find((r) => r.code === code);
  return found ? found.label : "Lý do khác";
}

export function countSessionStatusLabel(status: CountSessionStatus | string): string {
  switch (status) {
    case "OPEN":
      return "Đang kiểm kê";
    case "COMPLETED":
      return "Đã hoàn thành";
    case "CANCELLED":
      return "Đã hủy";
    case "EXPIRED":
      return "Đã hết hạn";
    default:
      return "Chưa rõ trạng thái";
  }
}

export function adjustmentStatusLabel(status: AdjustmentStatus | string): string {
  switch (status) {
    case "PENDING":
      return "Chờ duyệt";
    case "APPROVED":
      return "Đã duyệt";
    case "REJECTED":
      return "Đã từ chối";
    case "WITHDRAWN":
      return "Đã rút yêu cầu";
    default:
      return "Chưa rõ trạng thái";
  }
}

export function getRemainingSeconds(expiresAt: string, nowMs = Date.now()): number {
  const targetMs = Date.parse(expiresAt);
  if (!Number.isFinite(targetMs)) return 0;
  return Math.max(0, Math.ceil((targetMs - nowMs) / 1000));
}

export function formatRemainingDuration(remainingSeconds: number): string {
  const safe = Math.max(0, Math.floor(remainingSeconds));
  const mins = Math.floor(safe / 60);
  const secs = safe % 60;
  return `${String(mins).padStart(2, "0")}:${String(secs).padStart(2, "0")}`;
}

export function buildExtendRequestKey(sessionId: string, currentExtensionCount: number): string {
  return `extend-${sessionId}-${currentExtensionCount + 1}`;
}

export function canExtendSession(session: {
  status: CountSessionStatus | string;
  extensionCount: number;
  maxExtensions: number;
}): boolean {
  return session.status === "OPEN" && session.extensionCount < session.maxExtensions;
}

export function validateCountReason(
  deltaQuantity: number,
  reasonCode: DiscrepancyReasonCode | string | null | undefined,
  note: string | null | undefined,
): string | null {
  const trimmedNote = note?.trim() ?? "";
  if (trimmedNote.length > 500) {
    return "Ghi chú không được vượt quá 500 ký tự.";
  }
  if (Math.round(deltaQuantity * 1000) === 0) {
    return null;
  }
  if (!reasonCode) {
    return "Có chênh lệch so với tồn chốt sổ: vui lòng chọn lý do chênh lệch.";
  }
  if (!VALID_REASON_CODES.has(reasonCode)) {
    return "Mã lý do chênh lệch không hợp lệ.";
  }
  if (reasonCode === "OTHER" && !trimmedNote) {
    return "Khi chọn 'Khác', vui lòng nhập mô tả chi tiết trong phần ghi chú.";
  }
  return null;
}

export function isOverdueAdjustment(pendingHours: number, serverIsOverdue: boolean): boolean {
  return serverIsOverdue || pendingHours > 72;
}

export function formatWaitingDuration(pendingHours: number): string {
  const safeHours = Math.max(0, Math.floor(pendingHours));
  const days = Math.floor(safeHours / 24);
  const hours = safeHours % 24;
  const base =
    days > 0
      ? hours > 0
        ? `Đang chờ ${days} ngày ${hours} giờ`
        : `Đang chờ ${days} ngày`
      : `Đang chờ ${safeHours} giờ`;
  return safeHours > 72 ? `${base} (Quá hạn > 3 ngày)` : base;
}

export function normalizeCountQuantityInput(
  raw: string,
  scale: number,
): { valid: true; value: number } | { valid: false; error: string } {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { valid: false, error: "Vui lòng nhập số lượng thực tế." };
  }
  if (!/^-?\d+(\.\d+)?$/.test(trimmed)) {
    return { valid: false, error: "Số lượng thực tế phải là số hợp lệ." };
  }
  const num = Number(trimmed);
  if (!Number.isFinite(num) || num < 0) {
    return { valid: false, error: "Số lượng thực tế phải >= 0." };
  }
  const dotIdx = trimmed.indexOf(".");
  const fractionLen = dotIdx >= 0 ? trimmed.length - dotIdx - 1 : 0;
  if (scale === 0 && fractionLen > 0) {
    return { valid: false, error: "Đơn vị này chỉ nhận số nguyên." };
  }
  if (fractionLen > scale) {
    return { valid: false, error: `Tối đa ${scale} chữ số thập phân.` };
  }
  return { valid: true, value: num };
}

export function isSessionExpiredErrorCode(code: string | null | undefined): boolean {
  return (
    code === "SESSION_EXPIRED" ||
    code === "COUNT_SESSION_EXPIRED" ||
    code === "SESSION_ALREADY_CLOSED"
  );
}

export function mapStockCountErrorMessage(code: string | null | undefined, fallback?: string): string {
  switch (code) {
    case "NO_OTHER_OWNER_APPROVER":
      return "Bạn là Chủ hộ duy nhất trong cửa hàng nên không thể tạo yêu cầu tự duyệt điều chỉnh kho. Kết quả đếm đã được ghi nhận và phiên đã đóng.";
    case "APPROVER_VERIFICATION_UNAVAILABLE":
      return "Hệ thống không thể xác minh danh sách Chủ hộ phê duyệt từ dịch vụ xác thực. Kết quả đếm đã lưu nhưng chưa thể tạo yêu cầu điều chỉnh.";
    case "USER_ALREADY_HAS_OPEN_SESSION":
    case "ACTIVE_SESSION_ALREADY_EXISTS":
      return "Tài khoản này đang có một phiên kiểm kê khác chưa kết thúc.";
    case "PRODUCT_ALREADY_BEING_COUNTED":
      return "Sản phẩm này đang được một phiên kiểm kê khác khóa xử lý.";
    case "PRODUCT_HAS_ACTIVE_RESERVATION":
      return "Sản phẩm đang có đơn hàng giữ chỗ hoạt động, không thể mở phiên kiểm kê.";
    case "PRODUCT_HAS_PENDING_ADJUSTMENT":
      return "Sản phẩm đang có yêu cầu điều chỉnh chờ duyệt, chưa thể mở phiên mới.";
    case "SESSION_EXPIRED":
    case "COUNT_SESSION_EXPIRED":
      return "Phiên kiểm kê đã hết hạn. Vui lòng đồng bộ lại và mở phiên mới nếu cần đếm lại.";
    case "SESSION_ALREADY_CLOSED":
    case "COUNT_SESSION_ALREADY_CLOSED":
      return "Phiên kiểm kê đã đóng (hoàn thành hoặc đã hủy).";
    case "MAX_EXTENSIONS_REACHED":
    case "EXTENSION_LIMIT_REACHED":
      return "Phiên kiểm kê đã đạt giới hạn tối đa 2 lần gia hạn (35 phút).";
    case "CANCEL_REASON_REQUIRED":
      return "Chủ hộ khi hủy phiên kiểm kê của nhân viên khác bắt buộc nhập lý do.";
    case "DECISION_REASON_REQUIRED":
      return "Khi từ chối yêu cầu điều chỉnh bắt buộc nhập lý do.";
    case "WITHDRAW_REASON_REQUIRED":
      return "Khi rút yêu cầu điều chỉnh bắt buộc nhập lý do.";
    case "REASON_CODE_REQUIRED":
      return "Khi có chênh lệch kiểm kê bắt buộc chọn lý do.";
    case "INVALID_REASON_CODE":
      return "Mã lý do chênh lệch kiểm kê không hợp lệ.";
    case "ZERO_DELTA_ADJUSTMENT":
      return "Chênh lệch bằng 0 không thể duyệt biến động tồn kho.";
    case "BALANCE_NOT_INITIALIZED":
    case "BALANCE_NOT_FOUND":
      return "Sản phẩm chưa khởi tạo số dư tồn kho.";
    case "PRODUCT_NOT_FOUND":
      return "Không tìm thấy sản phẩm trong hộ kinh doanh.";
    case "INVALID_PRODUCT_METADATA":
      return "Thông tin đơn vị tính của sản phẩm không hợp lệ.";
    case "SELF_APPROVAL_FORBIDDEN":
      return "Người tạo yêu cầu điều chỉnh không được tự duyệt hoặc tự từ chối yêu cầu của chính mình.";
    case "ADJUSTMENT_BELOW_RESERVED":
    case "INSUFFICIENT_AVAILABLE_FOR_ADJUSTMENT":
      return "Không thể duyệt điều chỉnh vì tồn dự kiến sau duyệt nhỏ hơn lượng hàng đang giữ cho đơn hàng (S' < R). Yêu cầu vẫn giữ trạng thái chờ duyệt.";
    case "ALREADY_DECIDED":
    case "ADJUSTMENT_ALREADY_DECIDED":
      return "Yêu cầu điều chỉnh này đã được xử lý trước đó. Vui lòng tải lại danh sách mới nhất.";
    case "COUNT_SESSION_NOT_FOUND":
    case "ADJUSTMENT_NOT_FOUND":
    case "COUNT_NOT_FOUND":
      return "Không tìm thấy phiên kiểm kê hoặc yêu cầu điều chỉnh trong hộ kinh doanh.";
    case "RECOUNT_NOT_ALLOWED_FOR_APPROVED":
    case "RECOUNT_NOT_ALLOWED_FOR_STATUS":
      return "Chỉ có thể kiểm kê lại từ yêu cầu ở trạng thái Đã từ chối hoặc Đã rút yêu cầu.";
    case "RETURN_INCIDENT_VERIFICATION_UNAVAILABLE":
    case "INCIDENT_VERIFICATION_FAILED":
    case "RETURN_INCIDENT_UNAVAILABLE":
      return "Không thể xác minh liên kết sự cố trả hàng T14 vì phân hệ nhận hàng trả chưa sẵn sàng.";
    case "QUANTITY_OUT_OF_RANGE":
    case "INVALID_QUANTITY_SCALE":
      return "Số lượng kiểm kê vượt giới hạn hoặc không đúng quy tắc làm tròn của đơn vị tính.";
    default:
      return fallback && fallback.trim()
        ? fallback
        : "Không thể xử lý yêu cầu kiểm kê. Vui lòng kiểm tra trạng thái và thử lại.";
  }
}
