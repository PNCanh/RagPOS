import { cleanup, render, screen, within } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import { OverviewScreen } from "@/features/overview/screen";

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const sync = { dataVersion: 3, lastDataAppliedAt: null, syncStatus: "READY", lastSuccessfulReconcileAt: null };
function revenue(from: string, to: string, sales: number, orders: number) {
  const totals = { salesAmount: sales, refundAmount: 0, netAmount: sales, completedOrderCount: orders };
  return {
    from, to, groupBy: "day", timeZone: "Asia/Ho_Chi_Minh", currency: "VND", sync, totals,
    rows: [{ ...totals, period: to, periodStart: to, periodEnd: to, label: to }],
  };
}
const danisa = {
  productId: "p9", sku: "BK-009", barcode: null, productName: "Bánh quy bơ Danisa", unitCode: "hop", quantityScale: 0,
  productStatus: "ACTIVE", balanceInitialized: true, onHandQuantity: 2, reservedQuantity: 0, availableQuantity: 2,
  minimumQuantity: 3, stockStatus: "LOW_STOCK", isUnderThreshold: true, balanceVersion: 1, updatedAt: null, activeCountLocked: false,
};

function mockServer() {
  const fetch = vi.fn(async (url: string) => {
    const path = new URL(url, "http://x");
    if (path.pathname === "/api/reports/revenue") {
      const from = path.searchParams.get("from")!;
      const to = path.searchParams.get("to")!;
      return from === to ? Response.json(revenue(from, to, 254700, 3)) : Response.json(revenue(from, to, 1020000, 15));
    }
    if (path.pathname === "/api/products") return Response.json({ items: [], page: 0, size: 1, totalElements: 10, totalPages: 10 });
    if (path.pathname === "/api/inventory/balances") {
      expect(path.searchParams.get("underThreshold")).toBe("true");
      return Response.json({ items: [danisa], page: 0, size: 5, totalElements: 1, totalPages: 1, fetchedAt: "2026-12-22T03:00:00Z" });
    }
    if (path.pathname === "/api/orders") {
      expect(path.searchParams.get("status")).toBe("COMPLETED");
      return Response.json({ items: [{ orderId: "o1", orderNumber: "DH001", createdAt: "2026-12-22T03:15:00Z", totalAmount: 66000 }], hasNext: false });
    }
    if (path.pathname === "/api/orders/o1/customer") return Response.json({ customerId: "c1" });
    if (path.pathname === "/api/customers/c1") return Response.json({ customerId: "c1", fullName: "Nguyễn Thị Bích" });
    throw new Error(url);
  });
  vi.stubGlobal("fetch", fetch);
  return fetch;
}

it("fills the dashboard from report, product, inventory and order APIs", async () => {
  mockServer();
  render(<OverviewScreen />);
  expect(await screen.findByText("254.700đ")).toBeTruthy();
  expect(await screen.findByText("1.020.000đ")).toBeTruthy();
  expect(await screen.findByText("10")).toBeTruthy();
  const invoice = (await screen.findByText("DH001")).closest("tr")!;
  expect(within(invoice).getByText("DH001").getAttribute("href")).toBe("/invoices/o1");
  expect(within(invoice).getByText("Nguyễn Thị Bích")).toBeTruthy();
  expect(within(invoice).getByText("66.000đ")).toBeTruthy();
  expect(await screen.findByText("Bánh quy bơ Danisa")).toBeTruthy();
  expect(screen.getByText("Còn 2")).toBeTruthy();
});

it("says which part failed instead of showing zeros", async () => {
  vi.stubGlobal("fetch", vi.fn(async () => new Response(null, { status: 503 })));
  render(<OverviewScreen />);
  expect(await screen.findByText("Không tải được báo cáo doanh thu.")).toBeTruthy();
  expect(await screen.findByText("Không tải được danh sách hóa đơn.")).toBeTruthy();
  expect(await screen.findByText("Không tải được dữ liệu tồn kho.")).toBeTruthy();
  expect(screen.getAllByText("Không tải được").length).toBeGreaterThanOrEqual(3);
});
