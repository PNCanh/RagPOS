import React from "react";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { InventoryBalanceTab } from "@/features/inventory/balance-tab";
import { StockLedgerTab } from "@/features/inventory/ledger-tab";
import { OwnerAlertsBar } from "@/features/inventory/owner-alerts-bar";
import type { InventoryBalanceView } from "@/types/product-inventory";

const TENANT = "00000000-0000-0000-0000-000000000001";
const STAFF_A = "00000000-0000-0000-0000-000000000010";
const OWNER = "00000000-0000-0000-0000-000000000099";
const PROD_1 = "b0dc4222-d498-4e17-96d7-07c70dc70427";
const RES_1 = "def0bfe5-bb51-414e-bdf5-492d92b8492e";
const ORD_1 = "96444b1b-812d-4c54-ac7d-904ab48feb89";

function jsonRes(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function makeBalance(overrides: Partial<InventoryBalanceView> = {}): InventoryBalanceView {
  return {
    productId: PROD_1,
    sku: "SP000001",
    barcode: null,
    productName: "Trà xanh C2",
    unitCode: "chai",
    quantityScale: 0,
    productStatus: "ACTIVE",
    balanceInitialized: true,
    onHandQuantity: 20,
    reservedQuantity: 5,
    availableQuantity: 15,
    minimumQuantity: 3,
    isUnderThreshold: false,
    stockStatus: "NORMAL",
    activeCountLocked: false,
    hasPendingNegativeAdjustment: false,
    balanceVersion: 1,
    updatedAt: "2026-12-16T09:00:00Z",
    ...overrides,
  };
}

describe("Phase 3 Inventory Reservation UI & RBAC", () => {
  const originalFetch = globalThis.fetch;

  beforeEach(() => {
    window.localStorage.clear();
  });

  afterEach(() => {
    cleanup();
    window.localStorage.clear();
    globalThis.fetch = originalFetch;
  });

  it("R18 + R16: Staff sees R breakdown drawer without PII or release button, and ReconciliationPanel stays hidden", async () => {
    globalThis.fetch = (async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.startsWith("/api/inventory/balances?")) {
        return jsonRes({
          items: [makeBalance()],
          page: 0,
          size: 20,
          totalElements: 1,
          totalPages: 1,
          fetchedAt: "2026-12-16T09:00:00Z",
        });
      }
      if (url === `/api/inventory/balances/${PROD_1}/reservations`) {
        return jsonRes({
          productId: PROD_1,
          reservedTotal: 5,
          snapshotAt: "2026-12-16T09:00:00Z",
          lines: [
            {
              reservationId: RES_1,
              orderId: ORD_1,
              quantity: 5,
              reservedAt: "2026-12-16T08:55:00Z",
              expiresAt: "2026-12-16T09:05:00Z",
              status: "ACTIVE",
              priceVerificationStatus: "VERIFIED",
              requiresReconciliation: false,
            },
          ],
        });
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <InventoryBalanceTab
        tenantId={TENANT}
        userId={STAFF_A}
        isOwner={false}
        permissions={["inventory.read"]}
        onInspectLedger={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    const rBtn = await screen.findByRole("button", { name: "Xem chi tiết giữ hàng SP000001" });
    expect(rBtn.textContent).toContain("5 chai");
    expect(screen.queryByLabelText("Đơn giữ chỗ chờ đối soát")).toBeNull();

    fireEvent.click(rBtn);

    const dialog = await screen.findByRole("dialog");
    await waitFor(() => expect(within(dialog).getByText(ORD_1)).toBeTruthy());
    expect(within(dialog).getByText(/Tổng đang giữ \(R\):\s*5 chai/i)).toBeTruthy();
    expect(within(dialog).queryByRole("button", { name: /giải phóng|release/i })).toBeNull();
    expect(within(dialog).queryByText(/khách|phone|thanh toán|số tiền/i)).toBeNull();
  });

  it("K18: StockLedgerTab toggles cleanly between stock ledger (SALE_OUT) and reservation history subtab", async () => {
    const requestedUrls: string[] = [];
    globalThis.fetch = (async (input: RequestInfo | URL) => {
      const url = String(input);
      requestedUrls.push(url);
      if (url.startsWith("/api/inventory/ledger/stock?")) {
        return jsonRes({
          items: [
            {
              transactionId: "tx-sale-1",
              productId: PROD_1,
              sku: "SP000001",
              productName: "Trà xanh C2",
              movementType: "SALE_OUT",
              deltaQuantity: -3,
              beforeOnHand: 20,
              afterOnHand: 17,
              beforeReserved: 3,
              afterReserved: 0,
              unitCode: "chai",
              quantityScale: 0,
              voucherId: null,
              voucherCode: null,
              voucherType: null,
              sourceName: null,
              note: null,
              isInitialStock: false,
              reasonCode: "POS_SALE",
              reasonDetail: "Xuất bán đơn",
              compensatesTransactionId: null,
              compensatedByTransactionId: null,
              compensatedByTransactionIds: [],
              canCompensate: false,
              referenceId: ORD_1,
              referenceType: "ORDER",
              actorUserId: OWNER,
              createdAt: "2026-12-16T09:05:00Z",
            },
          ],
          page: 0,
          size: 20,
          totalElements: 1,
          totalPages: 1,
        });
      }
      if (url.startsWith("/api/inventory/ledger/reservations?")) {
        return jsonRes({
          items: [
            {
              historyId: "hist-1",
              reservationId: RES_1,
              orderId: ORD_1,
              productId: PROD_1,
              sku: "SP000001",
              productName: "Trà xanh C2",
              unitCode: "chai",
              quantityScale: 0,
              action: "RESERVE",
              quantityDelta: 5,
              reservedBefore: 0,
              reservedAfter: 5,
              actorUserId: null,
              sourceService: "order-service",
              reason: "Giữ hàng đơn bán",
              occurredAt: "2026-12-16T09:00:00Z",
            },
          ],
          page: 0,
          size: 20,
          totalElements: 1,
          totalPages: 1,
        });
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <StockLedgerTab
        tenantId={TENANT}
        userId={OWNER}
        isOwner={true}
        onClearProductFilter={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    await waitFor(() => expect(screen.getByText(/Xuất bán/i)).toBeTruthy());

    fireEvent.click(screen.getByRole("tab", { name: "Lịch sử giữ hàng" }));
    await waitFor(() => expect(screen.getByText(ORD_1)).toBeTruthy());
    expect(screen.getByText("order-service")).toBeTruthy();
    expect(screen.getByText(/\+5 chai/i)).toBeTruthy();

    fireEvent.change(screen.getByLabelText("Lọc theo mã đơn (UUID)"), {
      target: { value: ORD_1 },
    });
    await waitFor(() =>
      expect(
        requestedUrls.some(
          (u) => u.includes("/api/inventory/ledger/reservations?") && u.includes(`orderId=${ORD_1}`),
        ),
      ).toBe(true),
    );
  });

  it("R16 + V3-03 + R15/R17: Owner runs idempotent RECHECK_RESERVATION across 503 + lookup recovery and views R15/R17 alerts", async () => {
    const notify = vi.fn();
    let recheckAttempts = 0;
    const sentKeys: string[] = [];

    globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      if (url.startsWith("/api/inventory/balances?")) {
        return jsonRes({
          items: [makeBalance()],
          page: 0,
          size: 20,
          totalElements: 1,
          totalPages: 1,
          fetchedAt: "2026-12-16T09:00:00Z",
        });
      }
      if (url.startsWith("/api/inventory/reconciliations?")) {
        return jsonRes({
          items: [
            {
              reservationId: RES_1,
              orderId: ORD_1,
              status: "ACTIVE",
              priceVerificationStatus: "VERIFIED",
              requiresReconciliation: true,
              expiresAt: "2026-12-16T08:54:00Z",
              lastReconciliationAt: "2026-12-16T08:59:30Z",
              nextReconciliationAt: "2026-12-16T09:04:30Z",
              reconciliationAttempts: 3,
              reconciliationAlertedAt: "2026-12-16T08:59:10Z",
              lastOutcome: "UNKNOWN",
              lastDetail: "Order/Payment chưa phản hồi",
              lastCheckedAt: "2026-12-16T08:59:30Z",
              canManualRecheck: true,
            },
          ],
          page: 0,
          size: 20,
          totalElements: 1,
          totalPages: 1,
        });
      }
      if (url === `/api/inventory/reconciliations/${RES_1}/recheck`) {
        recheckAttempts += 1;
        const headers = new Headers(init?.headers);
        const key = headers.get("Idempotency-Key") || "";
        sentKeys.push(key);
        if (recheckAttempts === 1) {
          return jsonRes({ message: "Upstream timeout" }, 503);
        }
        return jsonRes({
          reconciliationId: "rec-done-1",
          reservationId: RES_1,
          orderId: ORD_1,
          reservationStatus: "EXPIRED",
          requiresReconciliation: false,
          outcome: "CLOSED_UNPAID",
          detail: "Đã khóa chưa thanh toán.",
          occurredAt: "2026-12-16T09:01:00Z",
        });
      }
      if (url.startsWith("/api/inventory/operations/RECHECK_RESERVATION/")) {
        return jsonRes({
          operationType: "RECHECK_RESERVATION",
          requestKey: sentKeys[0],
          status: "PROCESSING",
          resourceId: null,
          resourceCode: null,
          errorCode: null,
          rejectionClass: null,
          errorMessage: null,
          updatedAt: "2026-12-16T09:00:30Z",
        });
      }
      if (url.startsWith("/api/inventory/alerts?")) {
        return jsonRes({
          items: [
            {
              alertId: "al-15",
              alertType: "RECONCILIATION_OVERDUE",
              title: "Giữ chỗ quá hạn cần đối soát",
              referenceId: RES_1,
              referenceType: "STOCK_RESERVATION",
              status: "UNACKNOWLEDGED",
              summaryPayloadJson: JSON.stringify({
                reservationId: RES_1,
                orderId: ORD_1,
                expiresAt: "2026-12-16T08:54:00Z",
              }),
              createdAt: "2026-12-16T08:59:10Z",
            },
            {
              alertId: "al-17",
              alertType: "LATE_PAYMENT_AFTER_RELEASE",
              title: "Phát hiện thanh toán sau khi đã giải phóng giữ chỗ",
              referenceId: RES_1,
              referenceType: "STOCK_RESERVATION",
              status: "UNACKNOWLEDGED",
              summaryPayloadJson: JSON.stringify({
                reservationId: RES_1,
                orderId: ORD_1,
                paymentId: "pay-late-1",
                paidAt: "2026-12-16T09:02:00Z",
              }),
              createdAt: "2026-12-16T09:02:05Z",
            },
          ],
          unacknowledgedCount: 2,
          page: 0,
          size: 20,
          totalElements: 2,
          totalPages: 1,
        });
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <>
        <OwnerAlertsBar isOwner={true} onNotify={notify} />
        <InventoryBalanceTab
          tenantId={TENANT}
          userId={OWNER}
          isOwner={true}
          permissions={["inventory.read", "inventory.threshold.manage"]}
          onInspectLedger={vi.fn()}
          onNotify={notify}
        />
      </>,
    );

    const reconPanel = await screen.findByLabelText("Đơn giữ chỗ chờ đối soát");
    await waitFor(() => expect(within(reconPanel).getByText(ORD_1)).toBeTruthy());

    fireEvent.click(within(reconPanel).getByRole("button", { name: "Kiểm tra lại" }));

    // 503 triggers UNCERTAIN_LOCKED banner, then user clicks retry with exact same Idempotency-Key
    const retryBtns = await within(reconPanel).findAllByRole("button", {
      name: /Thử lại đúng lệnh cũ/i,
    });
    fireEvent.click(retryBtns[retryBtns.length - 1]);

    await waitFor(() =>
      expect(notify).toHaveBeenCalledWith(expect.stringContaining("Đã khóa chưa thanh toán")),
    );
    expect(sentKeys).toHaveLength(2);
    expect(sentKeys[0]).toBeTruthy();
    expect(sentKeys[1]).toBe(sentKeys[0]);

    // Verify OwnerAlertsBar renders both R15 & R17 alerts cleanly
    await waitFor(() =>
      expect(screen.getByRole("button", { name: "Xem tất cả cảnh báo" })).toBeTruthy(),
    );
    fireEvent.click(screen.getByRole("button", { name: "Xem tất cả cảnh báo" }));
    const alertDialog = await screen.findByRole("dialog");
    expect(within(alertDialog).getByText("Đối soát tồn kho quá hạn")).toBeTruthy();
    expect(within(alertDialog).getByText("Thanh toán muộn sau nhả giữ chỗ")).toBeTruthy();
    expect(within(alertDialog).getByText(/pay-late-1/)).toBeTruthy();
  });

  it("D12-02 + D12-07 + D12-09: disables manual recheck before expiry / PENDING_POST_CHECK and removes resolved item on stale 409 conflict", async () => {
    const notify = vi.fn();
    let recheckPostCalls = 0;
    let queuePoll = 0;
    const { ReconciliationPanel } = await import("@/features/inventory/reconciliation-panel");

    globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = String(input);
      if (url.startsWith("/api/inventory/reconciliations?")) {
        queuePoll += 1;
        if (queuePoll === 1) {
          return jsonRes({
            items: [
              {
                reservationId: RES_1,
                orderId: ORD_1,
                status: "ACTIVE",
                priceVerificationStatus: "PENDING_POST_CHECK",
                requiresReconciliation: false,
                expiresAt: "2026-12-16T09:10:00Z",
                lastReconciliationAt: null,
                nextReconciliationAt: null,
                reconciliationAttempts: 0,
                reconciliationAlertedAt: null,
                lastOutcome: null,
                lastDetail: null,
                lastCheckedAt: null,
                canManualRecheck: false,
              },
              {
                reservationId: "res-eligible-1",
                orderId: "ord-eligible-1",
                status: "ACTIVE",
                priceVerificationStatus: "VERIFIED",
                requiresReconciliation: true,
                expiresAt: "2026-12-16T08:50:00Z",
                lastReconciliationAt: "2026-12-16T08:55:00Z",
                nextReconciliationAt: null,
                reconciliationAttempts: 1,
                reconciliationAlertedAt: null,
                lastOutcome: "UNKNOWN",
                lastDetail: null,
                lastCheckedAt: "2026-12-16T08:55:00Z",
                canManualRecheck: true,
              },
            ],
            page: 0,
            size: 20,
            totalElements: 2,
            totalPages: 1,
          });
        }
        // After stale 409 refresh, terminal/resolved item is no longer in queue
        return jsonRes({
          items: [],
          page: 0,
          size: 20,
          totalElements: 0,
          totalPages: 0,
        });
      }
      if (url === "/api/inventory/reconciliations/res-eligible-1/recheck" && init?.method === "POST") {
        recheckPostCalls += 1;
        return jsonRes(
          {
            code: "RESERVATION_NOT_ACTIVE",
            rejectionClass: "DEFINITIVE_BUSINESS_REJECTION",
            message: "Giữ chỗ đã kết thúc (RELEASED) ở tab khác.",
            fieldErrors: {},
            lineErrors: [],
            timestamp: "2026-12-16T09:05:00Z",
          },
          409,
        );
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    render(
      <ReconciliationPanel
        tenantId={TENANT}
        userId={OWNER}
        isOwner={true}
        onNotify={notify}
      />,
    );

    const reconPanel = await screen.findByLabelText("Đơn giữ chỗ chờ đối soát");
    await waitFor(() => expect(within(reconPanel).getByText(ORD_1)).toBeTruthy());

    const buttons = within(reconPanel).getAllByRole("button", { name: "Kiểm tra lại" }) as HTMLButtonElement[];
    expect(buttons[0]?.disabled).toBe(true);
    expect(within(reconPanel).getByText(/Đang xác minh giá P15/i)).toBeTruthy();
    expect(buttons[1]?.disabled).toBe(false);

    // Clicking eligible item triggers 409 conflict -> notifies & refreshes queue to empty
    fireEvent.click(buttons[1]);
    await waitFor(() => expect(notify).toHaveBeenCalledWith(expect.stringContaining("Giữ chỗ đã kết thúc")));
    await waitFor(() =>
      expect(within(reconPanel).getByText(/Không có đơn giữ chỗ nào đang chờ đối soát/i)).toBeTruthy(),
    );
    expect(recheckPostCalls).toBe(1);
  });
});
