import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import { SalesScreen } from "@/features/sales/screen";
import { ReturnsScreen } from "@/features/returns/screen";
import { InvoiceDetailScreen, InvoicesScreen } from "@/features/invoices/screens";

const push = vi.fn();
vi.mock("next/navigation", () => ({ useRouter: () => ({ push }) }));
vi.mock("@/features/session/provider", () => ({
  useSession: () => ({ user: { userId: "u" }, hasPermission: () => true }),
}));

afterEach(() => {
  cleanup();
  sessionStorage.clear();
  vi.unstubAllGlobals();
});

const order = {
  orderId: "o", orderNumber: "DH001", createdBy: "u", createdAt: "2026-12-18T05:00:00Z",
  grossAmount: 25000, totalAmount: 25000, discountAmount: 0,
  lineDiscountAmount: 0, orderDiscountType: null, orderDiscountValue: null, orderDiscountAmount: 0,
  items: [{ productId: "p", orderItemId: "line", name: "Trà", quantity: 1, unitPrice: 25000, grossAmount: 25000,
    discountAmount: 0, orderDiscountShare: 0, totalAmount: 25000 }],
};
const root = "/api/orders/o";
function mockServer(status: string, qr = "NONE") {
  const calls: RequestInit[] = [];
  const fetch = vi.fn(async (url: string, init: RequestInit) => {
    if (url === "/api/orders" && init.method === "POST") return Response.json(order);
    if (url.startsWith("/api/orders?")) return Response.json({ items: [{ ...order, status }] });
    if (url === root) return Response.json({ ...order, status });
    if (url === root + "/customer") return Response.json({ customerId: null });
    if (url === root + "/confirm") status = "AWAITING_PAYMENT";
    else if (url === root + "/payment-status") return Response.json({ orderStatus: status, status: qr, qrPayload: null, paymentId: "pay" });
    else if (url.startsWith("/api/orders/products?")) return Response.json([{ productId: "p", productName: "Trà xanh", sellingPrice: 25000 }]);
    else if (url === root + "/items/p") return new Response(null, { status: 204 });
    else if (url === root + "/discount") return new Response(null, { status: 204 });
    else if (url === root + "/payments/cash") {
      calls.push(init);
      if (calls.length === 1) throw new TypeError("offline");
      status = "COMPLETED";
    } else if (url === root + "/receipt") return Response.json({ cashReceived: 30000, cashChange: 5000, paymentId: "pay", completedAt: order.createdAt });
    else if (url.startsWith("/api/returns?")) return Response.json({ items: [] });
    else if (url === "/api/auth/invoice-header?issuedBy=u") return Response.json({ businessName: "Tạp hóa Minh Anh", taxCode: "0318200001", address: "12 Lê Lợi, Q.1", issuedByName: "An Thu Ngân" });
    else throw new Error(url);
    return new Response(null, { status: 204 });
  });
  vi.stubGlobal("fetch", fetch);
  return { calls, fetch };
}

it("creates one server draft on double click and opens its URL", async () => {
  const { fetch } = mockServer("DRAFT");
  render(<SalesScreen />);
  const create = screen.getByText("Tạo đơn hàng mới");
  fireEvent.click(create);
  fireEvent.click(create);
  await vi.waitFor(() => expect(push).toHaveBeenCalledWith("/sales?orderId=o"));
  expect(fetch).toHaveBeenCalledTimes(1);
  expect(fetch.mock.calls[0][1].headers).toHaveProperty("Idempotency-Key");
});

it("confirms stock, retries cash with the same amount and key after reload, then links the receipt", async () => {
  const { calls } = mockServer("DRAFT");
  const first = render(<SalesScreen id="o" />);
  fireEvent.click(await screen.findByText("Xác nhận và giữ hàng"));
  fireEvent.change(await screen.findByLabelText("Tiền khách đưa (đ)"), { target: { value: "30000" } });
  fireEvent.click(screen.getByText("Xác nhận thanh toán"));
  await screen.findByText(/Chưa rõ kết quả lần xác nhận trước/);
  expect(screen.queryByText(/QR/)).toBeNull();
  expect(screen.queryByText(/Kiểm tra và hoàn tất/)).toBeNull();
  first.unmount();
  render(<SalesScreen id="o" />);
  await screen.findByText(/Chưa rõ kết quả lần xác nhận trước/);
  fireEvent.click(screen.getByText("Xác nhận thanh toán"));
  expect((await screen.findByText("Xem và in biên nhận")).getAttribute("href")).toBe("/invoices/o");
  expect(calls).toHaveLength(2);
  expect(calls[0].body).toBe('{"method":"CASH","cashReceived":30000}');
  expect(calls[0].headers).toHaveProperty("Idempotency-Key");
  expect(calls[1]).toEqual(calls[0]);
});

it("offers cash or transfer behind one confirm button, with no QR option", async () => {
  mockServer("AWAITING_PAYMENT");
  render(<SalesScreen id="o" />);
  await screen.findByText("Xác nhận thanh toán");
  expect(screen.getByRole("radio", { name: "Tiền mặt" }).getAttribute("aria-checked")).toBe("true");
  expect(screen.queryByText(/QR/)).toBeNull();
  expect(screen.getAllByRole("button", { name: /Xác nhận thanh toán/ })).toHaveLength(1);
});

it("pays by transfer for exactly the order total", async () => {
  const { calls } = mockServer("AWAITING_PAYMENT");
  render(<SalesScreen id="o" />);
  fireEvent.click(await screen.findByRole("radio", { name: "Chuyển khoản" }));
  expect(screen.queryByLabelText("Tiền khách đưa (đ)")).toBeNull();
  fireEvent.click(screen.getByText("Xác nhận thanh toán"));
  await screen.findByText(/Chưa rõ kết quả/); // the mock drops the first call
  fireEvent.click(screen.getByText("Xác nhận thanh toán"));
  await screen.findByText("Xem và in biên nhận");
  expect(calls[0].body).toBe('{"method":"TRANSFER","cashReceived":25000}');
  expect(calls[1]).toEqual(calls[0]);
});

it("blocks cash while an earlier payment is still pending", async () => {
  mockServer("AWAITING_PAYMENT", "PENDING");
  render(<SalesScreen id="o" />);
  await screen.findByText(/giao dịch thanh toán trước chờ xử lý/);
  expect(screen.queryByText("Xác nhận thanh toán")).toBeNull();
});

it("shows unit price and line total, and applies a discount on the whole invoice", async () => {
  const { fetch } = mockServer("DRAFT");
  render(<SalesScreen id="o" />);
  expect(await screen.findByText("Tên sản phẩm")).toBeTruthy();
  expect(screen.getByText("Đơn giá")).toBeTruthy();
  expect(screen.getByText("Thành tiền")).toBeTruthy();
  expect(screen.getByText("Khách phải trả")).toBeTruthy();
  fireEvent.change(screen.getByLabelText("Mức giảm hóa đơn"), { target: { value: "10" } });
  fireEvent.change(screen.getByLabelText("Kiểu giảm giá"), { target: { value: "PERCENT" } });
  fireEvent.click(screen.getByText("Áp dụng"));
  await vi.waitFor(() => expect(fetch).toHaveBeenCalledWith(root + "/discount", expect.objectContaining({
    method: "PUT", body: '{"type":"PERCENT","value":10}',
  })));
});

it("uses the server catalog and updates the existing line instead of creating a duplicate", async () => {
  const { fetch } = mockServer("DRAFT");
  render(<SalesScreen id="o" />);
  fireEvent.click(await screen.findByText("Thêm sản phẩm"));
  fireEvent.click(await screen.findByText("Trà xanh"));
  expect(fetch).toHaveBeenCalledWith(root + "/items/p", expect.objectContaining({
    method: "PATCH", body: '{"quantity":2}',
  }));
});

it("retries a failed refund on the same return and hides retry after settlement", async () => {
  const request = { ...order, returnId: "r", status: "APPROVED", refundStatus: "FAILED",
    stockReturnStatus: "PENDING", refundAmount: 25000, items: [] };
  const fetch = vi.fn(async (url: string) => {
    if (url === "/api/returns/r/refund/retry") {
      return Response.json({ ...request, refundStatus: "SUCCEEDED", status: "PROCESSING" });
    }
    if (url.startsWith("/api/returns?")) return Response.json({ items: [request], totalElements: 1 });
    return Response.json({ items: [] });
  });
  vi.stubGlobal("fetch", fetch);
  render(<ReturnsScreen />);
  fireEvent.click(await screen.findByText("Thử lại hoàn tiền"));
  await screen.findByText("Đã hoàn");
  expect(screen.queryByText("Thử lại hoàn tiền")).toBeNull();
  expect(fetch).toHaveBeenCalledWith("/api/returns/r/refund/retry", expect.objectContaining({ method: "POST" }));
});

it("loads the invoice list, saved lines, receipt and return action", async () => {
  mockServer("COMPLETED");
  const list = render(<InvoicesScreen />);
  expect((await screen.findByText("DH001")).getAttribute("href")).toBe("/invoices/o");
  list.unmount();
  render(<InvoiceDetailScreen id="o" />);
  await screen.findAllByText("Trà");
  await screen.findAllByText("5.000đ");
  fireEvent.click(screen.getByText("Trả hàng"));
  await screen.findByRole("dialog");
});

it("prints the invoice in four sections, on A4 or 80mm paper", async () => {
  mockServer("COMPLETED");
  render(<InvoiceDetailScreen id="o" />);
  const invoice = await screen.findByRole("article", { name: "Hóa đơn in" });
  const section = (name: string) => within(invoice).getByRole("region", { name });
  await within(invoice).findByText("Nhân viên: An Thu Ngân");
  expect(section("Thông tin cửa hàng").textContent).toContain("Tạp hóa Minh Anh");
  expect(section("Thông tin cửa hàng").textContent).toContain("12 Lê Lợi, Q.1");
  expect(section("Thông tin cửa hàng").textContent).toContain("MST: 0318200001");
  expect(section("Nhân viên xuất hóa đơn").textContent).toContain("DH001");
  const rows = within(section("Danh sách hàng")).getAllByRole("row").map(row => row.textContent);
  expect(rows).toEqual(["STTTên sản phẩmSLĐơn giáGiảmThành tiền", "1Trà1 25.000đ—25.000đ"]);
  const totals = section("Tổng").textContent;
  for (const text of ["Tiền hàng 25.000đ", "Tổng giảm giá 0đ", "Thành tiền 25.000đ", "Tiền khách đưa 30.000đ", "Tiền thừa 5.000đ"]) {
    expect(totals).toContain(text);
  }
  expect(invoice.className).toContain("paper-80mm");
  fireEvent.change(screen.getByLabelText("Khổ giấy"), { target: { value: "a4" } });
  expect(invoice.className).toContain("paper-a4");
  expect(invoice.querySelector("style")?.textContent).toContain("size: A4");
  const print = vi.fn();
  vi.stubGlobal("print", print);
  fireEvent.click(screen.getByText("In / Lưu PDF"));
  expect(print).toHaveBeenCalled();
});
