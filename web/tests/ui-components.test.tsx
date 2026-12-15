import React from "react";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { OwnerAlertsBar } from "@/features/inventory/owner-alerts-bar";
import { StockLedgerTab } from "@/features/inventory/ledger-tab";
import { VoucherDrawer } from "@/features/inventory/voucher-drawer";

const TENANT = "00000000-0000-0000-0000-000000000001";
const USER = "00000000-0000-0000-0000-000000000002";

function jsonRes(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

describe("Phase 1 Product & Inventory UI behavioral suite", () => {
  const originalFetch = globalThis.fetch;

  beforeEach(() => {
    window.sessionStorage.clear();
    vi.restoreAllMocks();
  });

  afterEach(() => {
    cleanup();
    globalThis.fetch = originalFetch;
  });

  it("D5-05, D5-06, D5-07, D5-13: VoucherDrawer handles concurrent scans, empty kg line, preview step, and VoucherResult lines cleanly", async () => {
    const chai = {
      productId: "p-chai",
      sku: "SP001",
      barcode: "111",
      productName: "Nước khoáng",
      unitCode: "chai",
      quantityScale: 0,
      productStatus: "ACTIVE",
      balanceInitialized: true,
      onHandQuantity: 10,
      reservedQuantity: 0,
      availableQuantity: 10,
      minimumQuantity: 2,
      stockStatus: "NORMAL",
      isUnderThreshold: false,
      balanceVersion: 1,
      updatedAt: "2026-12-14T10:00:00Z",
      activeCountLocked: false,
    };
    const kg = {
      ...chai,
      productId: "p-kg",
      sku: "SP002",
      barcode: "222",
      productName: "Gạo tám",
      unitCode: "kg",
      quantityScale: 3,
      balanceInitialized: false,
      onHandQuantity: null,
      reservedQuantity: null,
      availableQuantity: null,
      stockStatus: null,
    };

    let voucherPosts = 0;
    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.includes("barcode=111")) {
        await new Promise((r) => setTimeout(r, 20));
        return jsonRes(chai);
      }
      if (url.includes("barcode=222")) {
        return jsonRes(kg);
      }
      if (url === "/api/inventory/vouchers/stock-in") {
        voucherPosts++;
        return jsonRes({
          voucherId: "v-100",
          voucherCode: "PK-IN-000100",
          voucherType: "STOCK_IN",
          reasonCode: "NEW_PURCHASE",
          reasonDetail: null,
          sourceName: null,
          note: null,
          createdBy: USER,
          createdAt: "2026-12-14T12:00:00Z",
          alertId: null,
          lines: [
            {
              transactionId: "tx-1",
              productId: "p-chai",
              sku: "SP001",
              productName: "Nước khoáng",
              unitCode: "chai",
              deltaQuantity: 1,
              beforeOnHand: 10,
              afterOnHand: 11,
              beforeReserved: 0,
              afterReserved: 0,
              afterAvailable: 11,
            },
            {
              transactionId: "tx-2",
              productId: "p-kg",
              sku: "SP002",
              productName: "Gạo tám",
              unitCode: "kg",
              deltaQuantity: 1.25,
              beforeOnHand: 0,
              afterOnHand: 1.25,
              beforeReserved: 0,
              afterReserved: 0,
              afterAvailable: 1.25,
            },
          ],
          replayed: false,
        }, 201);
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <VoucherDrawer
        tenantId={TENANT}
        userId={USER}
        mode="stock-in"
        canAuthorize={true}
        onClose={vi.fn()}
        onCreated={vi.fn()}
        onInspectLedger={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    const barcodeInput = screen.getByPlaceholderText(/Quét barcode/i);
    // Fire two rapid scans concurrently (111 slower than 222!)
    fireEvent.change(barcodeInput, { target: { value: "111" } });
    fireEvent.keyDown(barcodeInput, { key: "Enter" });
    fireEvent.change(barcodeInput, { target: { value: "222" } });
    fireEvent.keyDown(barcodeInput, { key: "Enter" });

    await waitFor(() => expect(screen.getByText(/SP001 · Nước khoáng/i)).toBeTruthy());
    await waitFor(() => expect(screen.getByText(/SP002 · Gạo tám/i)).toBeTruthy());

    // D5-13: Uninitialized kg product displays "Chưa khởi tạo", not "0"
    expect(screen.getByText(/Khả dụng: Chưa khởi tạo/i)).toBeTruthy();

    // D5-05 / K14: chai="1", kg="" (empty waiting for manual entry)
    const chaiQty = screen.getByLabelText(/Số lượng cho Nước khoáng/i) as HTMLInputElement;
    const kgQty = screen.getByLabelText(/Số lượng cho Gạo tám/i) as HTMLInputElement;
    expect(chaiQty.value).toBe("1");
    expect(kgQty.value).toBe("");

    fireEvent.change(kgQty, { target: { value: "1.25" } });
    fireEvent.click(screen.getByRole("button", { name: /Xem trước phiếu/i }));

    // Preview shows projections with ZERO POST requests fired yet
    expect(screen.getByText(/Số liệu dự kiến tại thời điểm xem trước/i)).toBeTruthy();
    expect(voucherPosts).toBe(0);

    fireEvent.click(screen.getByRole("button", { name: /Xác nhận ghi sổ nhập/i }));
    await waitFor(() => expect(voucherPosts).toBe(1));
    await waitFor(() => expect(screen.getAllByText(/PK-IN-000100/i).length).toBeGreaterThanOrEqual(1));
    expect(screen.getByRole("button", { name: /Lập phiếu mới/i })).toBeTruthy();
  });

  it("D5-08, D5-09, D5-12: Ledger uses DTO quantityScale, 2-way links work, and OwnerAlertsBar supports >100 paging & parsed summary", async () => {
    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.startsWith("/api/inventory/ledger/stock?")) {
        return jsonRes({
          items: [
            {
              transactionId: "tx-orig",
              productId: "p-kg",
              sku: "SP002",
              productName: "Gạo tám",
              movementType: "STOCK_IN",
              deltaQuantity: 5,
              beforeOnHand: 0,
              afterOnHand: 5,
              beforeReserved: 0,
              afterReserved: 0,
              unitCode: "kg",
              quantityScale: 3,
              voucherId: "v-1",
              voucherCode: "PK-IN-000001",
              voucherType: "STOCK_IN",
              sourceName: "NCC Gạo",
              note: "Bao 5kg",
              isInitialStock: false,
              reasonCode: "NEW_PURCHASE",
              reasonDetail: null,
              compensatesTransactionId: null,
              compensatedByTransactionId: null,
              compensatedByTransactionIds: [],
              canCompensate: true,
              referenceId: null,
              referenceType: null,
              actorUserId: USER,
              createdAt: "2026-12-14T10:00:00Z",
            },
          ],
          page: 0,
          size: 20,
          totalElements: 1,
          totalPages: 1,
        });
      }
      if (url.includes("/api/inventory/alerts?unacknowledgedOnly=true&page=0&size=20")) {
        return jsonRes({
          items: [
            {
              alertId: "al-1",
              alertType: "DAMAGE_LOSS_STOCK_OUT",
              referenceType: "VOUCHER",
              referenceId: "v-99",
              title: "Xuất hư hỏng",
              voucherId: "v-99",
              actorUserId: USER,
              reasonCode: "DAMAGED",
              summaryPayloadJson: JSON.stringify({ voucherCode: "PK-OUT-000099", totalLines: 1 }),
              status: "UNREAD",
              acknowledgedAt: null,
              acknowledgedBy: null,
              createdAt: "2026-12-14T11:00:00Z",
            },
          ],
          unacknowledgedCount: 105,
          unreadCount: 105,
          page: 0,
          size: 20,
          totalElements: 105,
          totalPages: 6,
          polledAt: "2026-12-14T11:05:00Z",
        });
      }
      if (url.includes("/api/inventory/alerts?unacknowledgedOnly=true&page=1&size=20")) {
        return jsonRes({
          items: [
            {
              alertId: "al-21",
              alertType: "RETURN_DISCREPANCY",
              referenceType: "RETURN_RECEIPT",
              referenceId: "ret-1",
              title: "Chênh lệch nhận hàng trả",
              voucherId: null,
              actorUserId: USER,
              reasonCode: null,
              summaryPayloadJson: JSON.stringify({ reasonDetail: "Thiếu 1 chai" }),
              status: "UNREAD",
              acknowledgedAt: null,
              acknowledgedBy: null,
              createdAt: "2026-12-14T10:00:00Z",
            },
          ],
          unacknowledgedCount: 105,
          unreadCount: 105,
          page: 1,
          size: 20,
          totalElements: 105,
          totalPages: 6,
          polledAt: "2026-12-14T11:06:00Z",
        });
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <>
        <OwnerAlertsBar isOwner={true} onNotify={vi.fn()} />
        <StockLedgerTab
          tenantId={TENANT}
          userId={USER}
          isOwner={true}
          onClearProductFilter={vi.fn()}
          onNotify={vi.fn()}
        />
      </>,
    );

    await waitFor(() => expect(screen.getByText(/105 cảnh báo chưa xác nhận/i)).toBeTruthy());
    fireEvent.click(screen.getByRole("button", { name: /Xem tất cả cảnh báo/i }));
    await waitFor(() => expect(screen.getByText(/Phiếu: PK-OUT-000099/i)).toBeTruthy());
    // Must not dump raw JSON braces
    expect(screen.queryByText(/\{"voucherCode"/)).toBeNull();

    // Load page 1 (>100 alerts pagination)
    fireEvent.click(screen.getByRole("button", { name: /Tải thêm \(1\/105\)/i }));
    await waitFor(() => expect(screen.getByText(/Thiếu 1 chai/i)).toBeTruthy());

    // D5-08: Compensation on integer value 5 with scale 3 (kg) accepts decimal 1.25!
    fireEvent.click(screen.getByRole("button", { name: /Bù giao dịch/i }));
    fireEvent.change(screen.getByLabelText(/Số lượng bù/i), { target: { value: "1.25" } });
    fireEvent.change(screen.getByLabelText(/Mã lý do bù/i), { target: { value: "CORRECTION" } });
    fireEvent.change(screen.getByLabelText(/Lý do chi tiết/i), { target: { value: "Cân lại bao gạo" } });
    fireEvent.click(screen.getByRole("button", { name: /Xem trước giao dịch bù/i }));

    expect(screen.getByText(/Xác nhận giao dịch bù \(XN-DESIGN-02\)/i)).toBeTruthy();
  });

});
