import { afterEach, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { InvoiceDetailScreen } from "@/features/invoices/screens";
import { SalesScreen } from "@/features/sales/screen";
import { pos, orderApi } from "@/features/sales/api";
import type { Order } from "@/types/order";

const session = vi.hoisted(() => ({ owner: false, replace: vi.fn() }));
vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: session.replace }) }));
vi.mock("@/features/session/provider", () => ({
  useSession: () => ({
    user: { userId: session.owner ? "owner" : "cashier" },
    hasPermission: (code: string) => code === "sales.order.create" || (session.owner && code === "sales.order.cancel"),
  }),
}));

function setup(owner: boolean, pending: boolean, draft = false) {
  session.owner = owner;
  vi.spyOn(orderApi, "get").mockResolvedValue({
    createdBy: "cashier", orderId: "a", orderNumber: "POS-1", createdAt: new Date().toISOString(),
    status: draft ? "DRAFT" : "AWAITING_PAYMENT", totalAmount: 10, grossAmount: 10, discountAmount: 0,
    items: [{ name: "Bánh", productId: "p", quantity: 2, sku: "SP1", unit: "hop", unitPrice: 5, totalAmount: 10 }],
  } as Order);
  vi.spyOn(pos, "customer").mockResolvedValue({ customerId: null });
  vi.spyOn(pos, "status").mockResolvedValue({ orderStatus: "AWAITING_PAYMENT", status: pending ? "PENDING" : "NONE",
    qrPayload: null, paymentId: null, expiresAt: null });
}

afterEach(() => {
  cleanup();
  sessionStorage.clear();
  vi.restoreAllMocks();
  session.replace.mockClear();
});

it.each([SalesScreen, InvoiceDetailScreen])("owner cancels another user's pending order once via %s", async Screen => {
  setup(true, true);
  const cancel = vi.spyOn(pos, "cancel").mockResolvedValue(undefined);
  render(<Screen id="a" />);
  fireEvent.click(await screen.findByText("Hủy đơn"));
  expect(screen.queryByText("Tiếp tục đơn")).toBeNull();
  expect(screen.queryByText("Hủy QR")).toBeNull();
  const submit = screen.getByText("Xác nhận hủy đơn") as HTMLButtonElement;
  expect(submit.disabled).toBe(true);
  fireEvent.change(screen.getByLabelText("Lý do hủy đơn"), { target: { value: "  Khách đổi ý " } });
  fireEvent.click(submit);
  await waitFor(() => expect(cancel).toHaveBeenCalledWith("a", "Khách đổi ý"));
  expect(cancel).toHaveBeenCalledTimes(1);
});

it("cashier must cancel QR manually and cannot cancel the order", async () => {
  setup(false, true);
  render(<SalesScreen id="a" />);
  expect(await screen.findByText("Hủy QR")).toBeTruthy();
  expect((screen.getByText("Sửa đơn") as HTMLButtonElement).disabled).toBe(true);
  expect(screen.queryByText("Hủy đơn")).toBeNull();
});

it("revision requires explicit confirmation and opens the returned draft", async () => {
  setup(false, false);
  const revise = vi.spyOn(pos, "revise").mockResolvedValue({ orderId: "b" });
  render(<SalesScreen id="a" />);
  await screen.findByText("Thu tiền mặt");
  fireEvent.click(screen.getByText("Sửa đơn"));
  fireEvent.click(screen.getByText("Quay lại"));
  expect(revise).not.toHaveBeenCalled();
  fireEvent.click(screen.getByText("Sửa đơn"));
  fireEvent.click(screen.getByText("Đồng ý tạo nháp mới"));
  await waitFor(() => expect(session.replace).toHaveBeenCalledWith("/sales?orderId=b"));
  expect(revise).toHaveBeenCalledTimes(1);
});

it("a counted draft line blocks reserve but remains removable, a pending adjustment only warns", async () => {
  setup(false, false, true);
  const counts = vi.spyOn(pos, "counts").mockResolvedValue([{ productId: "p", isBeingCounted: true,
    countSessionExpiresAt: new Date(Date.now() + 60000).toISOString(), hasPendingNegativeAdjustment: false }]);
  render(<SalesScreen id="a" />);
  await screen.findByText(/Đang kiểm kê/);
  const confirm = screen.getByText("Xác nhận và giữ hàng") as HTMLButtonElement;
  expect(confirm.disabled).toBe(true);
  expect((screen.getByText("Xóa") as HTMLButtonElement).disabled).toBe(false);
  counts.mockResolvedValue([{ productId: "p", isBeingCounted: false,
    countSessionExpiresAt: null, hasPendingNegativeAdjustment: true }]);
  fireEvent.focus(window);
  await screen.findByText("Có điều chỉnh giảm chờ duyệt");
  expect(confirm.disabled).toBe(false);
});
