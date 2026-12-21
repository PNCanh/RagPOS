import type { ReportRecord } from "@/types/ragpos";
// TODO(T05): replace with data from report-service. No fixtures are bundled any more.
export function collectReport() {
  const days: ReportRecord[] = [];
  return {
    days,
    totals: { orders: 0, customers: 0, gross: 0, discount: 0, refund: 0 },
    revenue: 0,
  };
}
const iso = (d: Date) =>
  `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
const shift = (days: number) => {
  const d = new Date();
  d.setDate(d.getDate() + days);
  return iso(d);
};
export function getPeriod(period: string): [string, string] {
  if (period === "today") return [shift(0), shift(0)];
  if (period === "yesterday") return [shift(-1), shift(-1)];
  if (period === "month") {
    const now = new Date();
    return [
      iso(new Date(now.getFullYear(), now.getMonth(), 1)),
      iso(new Date(now.getFullYear(), now.getMonth() + 1, 0)),
    ];
  }
  return [shift(-6), shift(0)];
}
