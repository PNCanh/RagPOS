import { DEMO_TODAY, REPORT_RECORDS } from "@/features/demo/data";
import type { Order, ReportRecord, ReturnRequest } from "@/types/ragpos";
export function collectReport(
  storeId: string,
  start: string,
  end: string,
  orders: Order[],
  returns: ReturnRequest[],
) {
  const records = REPORT_RECORDS.filter(
    (item) =>
      (!storeId || item.storeId === storeId) &&
      item.date >= start &&
      item.date <= end,
  );
  const extra: ReportRecord[] = orders
    .filter(
      (item) =>
        item.id.startsWith("demo-") &&
        item.status === "completed" &&
        (!storeId || item.storeId === storeId) &&
        item.date.slice(0, 10) >= start &&
        item.date.slice(0, 10) <= end,
    )
    .map((item) => ({
      date: item.date.slice(0, 10),
      storeId: item.storeId,
      orders: 1,
      customers: 1,
      gross: item.total + item.discount,
      discount: item.discount,
      refund: 0,
    }));
  if (DEMO_TODAY >= start && DEMO_TODAY <= end)
    for (const request of returns.filter(
      (item) => item.status === "approved",
    )) {
      const order = orders.find((item) => item.id === request.orderId);
      if (order && (!storeId || order.storeId === storeId))
        extra.push({
          date: DEMO_TODAY,
          storeId: order.storeId,
          orders: 0,
          customers: 0,
          gross: 0,
          discount: 0,
          refund: request.amount,
        });
    }
  const grouped = new Map<string, ReportRecord>();
  for (const item of [...records, ...extra]) {
    const previous = grouped.get(item.date);
    grouped.set(
      item.date,
      previous
        ? {
            ...previous,
            orders: previous.orders + item.orders,
            customers: previous.customers + item.customers,
            gross: previous.gross + item.gross,
            discount: previous.discount + item.discount,
            refund: previous.refund + item.refund,
          }
        : { ...item },
    );
  }
  const days = [...grouped.values()].sort((a, b) =>
    a.date.localeCompare(b.date),
  );
  const totals = days.reduce(
    (sum, row) => ({
      orders: sum.orders + row.orders,
      customers: sum.customers + row.customers,
      gross: sum.gross + row.gross,
      discount: sum.discount + row.discount,
      refund: sum.refund + row.refund,
    }),
    { orders: 0, customers: 0, gross: 0, discount: 0, refund: 0 },
  );
  return {
    days,
    totals,
    revenue: totals.gross - totals.discount - totals.refund,
  };
}
export function getPeriod(period: string): [string, string] {
  if (period === "today") return [DEMO_TODAY, DEMO_TODAY];
  if (period === "yesterday") return ["2026-10-11", "2026-10-11"];
  if (period === "month") return ["2026-10-01", "2026-10-31"];
  return ["2026-10-05", "2026-10-11"];
}
