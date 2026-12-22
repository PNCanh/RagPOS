import type { ProductExportRow, ProductStatus } from "../../types/product-inventory.ts";

export interface UnitOption {
  code: string;
  label: string;
  quantityScale: 0 | 3;
}

export const PRODUCT_UNITS: readonly UnitOption[] = [
  { code: "cai", label: "Cái", quantityScale: 0 },
  { code: "chai", label: "Chai", quantityScale: 0 },
  { code: "lon", label: "Lon", quantityScale: 0 },
  { code: "hop", label: "Hộp", quantityScale: 0 },
  { code: "goi", label: "Gói", quantityScale: 0 },
  { code: "tui", label: "Túi", quantityScale: 0 },
  { code: "thung", label: "Thùng", quantityScale: 0 },
  { code: "bo", label: "Bộ", quantityScale: 0 },
  { code: "kg", label: "Kg", quantityScale: 3 },
  { code: "lit", label: "Lít", quantityScale: 3 },
] as const;

export function getUnitOption(unitCode: string): UnitOption | undefined {
  const normalized = unitCode.trim().toLowerCase();
  return PRODUCT_UNITS.find((u) => u.code === normalized);
}

export function validateCategoryName(raw: string): { value?: string; error?: string } {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { error: "Tên danh mục không được để trống." };
  }
  if (trimmed.length > 150) {
    return { error: "Tên danh mục tối đa 150 ký tự sau chuẩn hóa." };
  }
  return { value: trimmed };
}

export function validateProductName(raw: string): { value?: string; error?: string } {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { error: "Tên sản phẩm không được để trống." };
  }
  if (trimmed.length > 200) {
    return { error: "Tên sản phẩm tối đa 200 ký tự sau chuẩn hóa." };
  }
  return { value: trimmed };
}

export function validateManualSku(raw: string): { value?: string | null; error?: string } {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { value: null };
  }
  const upper = trimmed.toUpperCase();
  if (upper.length > 64) {
    return { error: "Mã SKU tối đa 64 ký tự." };
  }
  if (!/^[A-Z0-9._-]+$/.test(upper)) {
    return { error: "Mã SKU chỉ gồm chữ in hoa, số và ký tự ., _, -." };
  }
  return { value: upper };
}

export function validateBarcode(raw: string): { value?: string | null; error?: string } {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { value: null };
  }
  if (trimmed.length > 64) {
    return { error: "Mã vạch tối đa 64 ký tự." };
  }
  if (/\s/.test(trimmed)) {
    return { error: "Mã vạch không được chứa khoảng trắng ở giữa." };
  }
  return { value: trimmed };
}

export function validateSellingPriceVnd(raw: string): { value?: number; error?: string } {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { error: "Giá bán không được để trống." };
  }
  if (!/^\d+$/.test(trimmed)) {
    return { error: "Giá bán VND phải là số nguyên dương (không có phần thập phân)." };
  }
  const num = Number(trimmed);
  if (!Number.isSafeInteger(num) || num <= 0 || num > 999_999_999_999) {
    return { error: "Giá bán VND phải lớn hơn 0 và nằm trong giới hạn cho phép." };
  }
  return { value: num };
}

export function validateQuantityByScale(
  raw: string,
  quantityScale: number,
  {
    allowZero = false,
    allowEmpty = false,
    label = "Số lượng",
  }: { allowZero?: boolean; allowEmpty?: boolean; label?: string } = {},
): { value?: number | null; error?: string } {
  const trimmed = raw.trim();
  if (!trimmed) {
    if (allowEmpty) return { value: null };
    return { error: `${label} không được để trống.` };
  }
  if (!/^\d+(?:\.\d+)?$/.test(trimmed)) {
    return { error: `${label} phải là số không âm hợp lệ.` };
  }
  const parts = trimmed.split(".");
  if (quantityScale === 0 && parts.length > 1 && /[1-9]/.test(parts[1])) {
    return { error: `${label} cho đơn vị đếm nguyên chỉ chấp nhận số nguyên.` };
  }
  if (parts.length > 1 && parts[1].replace(/0+$/, "").length > quantityScale) {
    return {
      error: `${label} chỉ cho phép tối đa ${quantityScale} chữ số thập phân.`,
    };
  }
  const num = Number(trimmed);
  if (!Number.isFinite(num) || num < 0 || (!allowZero && num <= 0)) {
    return { error: allowZero ? `${label} phải >= 0.` : `${label} phải > 0.` };
  }
  if (num > 999_999_999_999_999) {
    return { error: `${label} vượt quá giới hạn tối đa.` };
  }
  return { value: Number(num.toFixed(quantityScale)) };
}

const FORMULA_LEADING = /^[=+\-@\t\r]/;

export function sanitizeSpreadsheetText(value: string | null | undefined): string {
  if (value == null || value === "") return "";
  if (FORMULA_LEADING.test(value)) {
    return `'${value}`;
  }
  return value;
}

export function statusLabelVi(status: ProductStatus): string {
  switch (status) {
    case "ACTIVE":
      return "Đang bán";
    case "INACTIVE":
      return "Tạm ẩn";
    case "DISCONTINUED":
      return "Ngừng kinh doanh";
  }
}

export const PRODUCT_EXPORT_HEADERS = [
  "SKU",
  "Mã vạch",
  "Tên sản phẩm",
  "Danh mục",
  "Đơn vị",
  "Giá bán (VND)",
  "Tiền tệ",
  "Trạng thái",
] as const;

export function buildProductExportRows(rows: ProductExportRow[]): (string | number)[][] {
  return [
    [...PRODUCT_EXPORT_HEADERS],
    ...rows.map((row) => [
      sanitizeSpreadsheetText(row.sku),
      sanitizeSpreadsheetText(row.barcode),
      sanitizeSpreadsheetText(row.productName),
      sanitizeSpreadsheetText(row.categoryName),
      row.unitCode,
      row.sellingPrice,
      row.currency || "VND",
      statusLabelVi(row.status),
    ]),
  ];
}

export function unitLabel(code?: string | null) {
  return code ? getUnitOption(code)?.label ?? "Đơn vị khác" : "—";
}

export function initialStockLabel(status: string | null) {
  if (!status) return "Chưa khởi tạo";
  const labels: Record<string, string> = {
    SUCCEEDED: "Đã khởi tạo", FAILED: "Không thành công", RETRY_REQUIRED: "Cần thử lại",
    PENDING: "Đang chờ", PROCESSING: "Đang xử lý", NEEDS_RECONCILIATION: "Cần đối soát",
    NOT_FOUND: "Chưa tìm thấy",
  };
  return labels[status] ?? "Chưa rõ trạng thái";
}

export function productActionLabel(action: string) {
  const labels: Record<string, string> = {
    CREATE: "Tạo sản phẩm", UPDATE: "Cập nhật sản phẩm", DISCONTINUE: "Ngừng bán", REACTIVATE: "Bán lại",
  };
  return labels[action] ?? "Thay đổi sản phẩm";
}

export function productSnapshotLabel(json: string) {
  try {
    const data = JSON.parse(json);
    return [data.sku, data.productName, data.barcode, data.categoryName,
      data.unitCode && unitLabel(data.unitCode),
      typeof data.sellingPrice === "number" && data.sellingPrice.toLocaleString("vi-VN") + " đ",
      data.status && statusLabelVi(data.status)].filter(Boolean).join(" · ") || "Chưa có thông tin";
  } catch {
    return "Chưa đọc được chi tiết thay đổi";
  }
}
