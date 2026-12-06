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
