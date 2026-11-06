export function formatMoney(value: number) {
  return (
    new Intl.NumberFormat("vi-VN", { maximumFractionDigits: 0 }).format(value) +
    "đ"
  );
}
export function formatNumber(value: number) {
  return new Intl.NumberFormat("vi-VN").format(value);
}
export function formatDate(value: string) {
  const [y, m, d] = value.slice(0, 10).split("-");
  return `${d}/${m}/${y}`;
}
export function normalizeText(value: string) {
  return value
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .replace(/đ/g, "d")
    .replace(/Đ/g, "D")
    .toLowerCase()
    .trim();
}
export async function downloadExcel(
  filename: string,
  rows: (string | number)[][],
  {
    sheetName = "Du lieu",
    headerRow = 0,
    moneyColumns = [],
  }: {
    sheetName?: string;
    headerRow?: number;
    moneyColumns?: number[];
  } = {},
) {
  const { default: writeExcelFile } = await import("write-excel-file/browser");
  const data = rows.map((row, rowIndex) =>
    row.map((value, columnIndex) => ({
      value,
      // Keep identifiers and user-entered text as text, including leading zeros
      // and strings beginning with "=". Only actual numbers become numeric cells.
      type: typeof value === "number" ? Number : String,
      format:
        typeof value === "number"
          ? moneyColumns.includes(columnIndex)
            ? '#,##0" đ"'
            : "#,##0"
          : "@",
      ...(rowIndex === headerRow
        ? {
            fontWeight: "bold" as const,
            backgroundColor: "#0F172A",
            textColor: "#FFFFFF",
          }
        : row[0] === "TỔNG CỘNG"
          ? { fontWeight: "bold" as const, backgroundColor: "#E2E8F0" }
          : {}),
    })),
  );
  const columns = Array.from(
    { length: Math.max(...rows.map((row) => row.length), 0) },
    (_, columnIndex) => ({
      width: Math.min(
        48,
        Math.max(
          16,
          ...rows
            .slice(headerRow)
            .map((row) => String(row[columnIndex] ?? "").length + 3),
        ),
      ),
    }),
  );
  await writeExcelFile(data, {
    sheet: sheetName,
    columns,
    stickyRowsCount: headerRow + 1,
  }).toFile(filename);
}
