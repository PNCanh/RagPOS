import React from "react";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { buildRecoveryStorageKey, canonicalHash } from "@/lib/submission-guard";
import { StockLedgerTab } from "@/features/inventory/ledger-tab";
import type { LedgerEntryView } from "@/types/product-inventory";

const TENANT = "00000000-0000-0000-0000-000000000001";
const USER = "00000000-0000-0000-0000-000000000002";

function jsonRes(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

describe("Đợt 8 comprehensive UI & recovery regressions (D7-01 through D7-06)", () => {
  const originalFetch = globalThis.fetch;

  beforeEach(() => {
    window.sessionStorage.clear();
    vi.restoreAllMocks();
  });

  afterEach(() => {
    cleanup();
    globalThis.fetch = originalFetch;
  });

  it("D7-04 & D7-03: renders service ledger entries (actorUserId=null) cleanly and blocks malformed compensation balance", async () => {
    const svcEntry: LedgerEntryView = {
      transactionId: "tx-svc-1",
      productId: "prod-1",
      sku: "SP000001",
      productName: "Trà xanh",
      movementType: "SALE_OUT",
      deltaQuantity: -2,
      beforeOnHand: 10,
      afterOnHand: 8,
      beforeReserved: 2,
      afterReserved: 0,
      unitCode: "chai",
      quantityScale: 0,
      voucherId: null,
      voucherCode: null,
      voucherType: null,
      sourceName: null,
      note: null,
      isInitialStock: false,
      reasonCode: "POS_ORDER",
      reasonDetail: null,
      compensatesTransactionId: null,
      compensatedByTransactionId: null,
      compensatedByTransactionIds: [],
      canCompensate: false,
      referenceId: "00000000-0000-0000-0000-000000000999",
      referenceType: "ORDER",
      actorUserId: null,
      sourceService: "order-service",
      createdAt: "2026-12-14T10:00:00Z",
    };
    const manualOutEntry: LedgerEntryView = {
      ...svcEntry,
      transactionId: "tx-out-2",
      movementType: "STOCK_OUT",
      deltaQuantity: -3,
      beforeOnHand: 8,
      afterOnHand: 5,
      voucherId: "v-2",
      voucherCode: "PK-OUT-000002",
      voucherType: "STOCK_OUT",
      reasonCode: "DAMAGED",
      reasonDetail: "Vỡ",
      referenceType: "VOUCHER",
      canCompensate: true,
      actorUserId: USER,
      sourceService: "inventory-service",
    };

    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.startsWith("/api/inventory/ledger/stock")) {
        return jsonRes({ items: [svcEntry, manualOutEntry], page: 0, size: 20, totalElements: 2, totalPages: 1 });
      }
      // Malformed balance: initialized=true but reservedQuantity=undefined (D7-03)
      if (url.startsWith("/api/inventory/balances/prod-1")) {
        return jsonRes({
          productId: "prod-1",
          sku: "SP000001",
          barcode: null,
          productName: "Trà xanh",
          unitCode: "chai",
          quantityScale: 0,
          productStatus: "ACTIVE",
          balanceInitialized: true,
          onHandQuantity: 5,
          availableQuantity: 5,
          minimumQuantity: 2,
          stockStatus: "NORMAL",
          isUnderThreshold: false,
          balanceVersion: 1,
          updatedAt: "2026-12-14T10:00:00Z",
          activeCountLocked: false,
        });
      }
      return jsonRes({}, 404);
    });

    render(
      <StockLedgerTab
        tenantId={TENANT}
        userId={USER}
        isOwner={true}
        onClearProductFilter={() => {}}
        onNotify={() => {}}
      />,
    );

    const table = await screen.findByRole("table");
    const svcRowText = await within(table).findByText("Xuất bán");
    expect(svcRowText).toBeTruthy();

    // Open detail of service transaction -> displays Hệ thống (order-service), never raw null
    const svcRow = svcRowText.closest("tr")!;
    fireEvent.click(within(svcRow).getByText("Chi tiết"));
    expect(await screen.findByText(/Hệ thống \(order-service\)/)).toBeTruthy();
    expect(screen.queryByText(/Actor:\s*null/)).toBeNull();
    fireEvent.click(screen.getByLabelText("Đóng"));

    // Try compensating manualOutEntry -> malformed balance response rejected by validator, cannot confirm!
    const outRow = screen.getByText("PK-OUT-000002").closest("tr")!;
    fireEvent.click(within(outRow).getByText("Bù giao dịch"));
    fireEvent.change(screen.getByLabelText(/Mã lý do bù/), { target: { value: "CORRECTION" } });
    fireEvent.change(screen.getByLabelText(/Lý do chi tiết/), { target: { value: "Nhập sai" } });
    fireEvent.click(screen.getByRole("button", { name: "Xem trước giao dịch bù" }));

    expect(await screen.findByText(/không đúng cấu trúc dữ liệu hợp lệ/i)).toBeTruthy();
    const confirmBtn = screen.getByRole("button", { name: "Xác nhận bù giao dịch" }) as HTMLButtonElement;
    expect(confirmBtn.disabled).toBe(true);
  });

  it("D7-05: resolves hidden COMPENSATE_STOCK & multiple pending ops directly after reload without auto-resending writes, and isolates refresh failures", async () => {
    const compPayload = { quantity: 2, reasonCode: "CORRECTION", reasonDetail: "Sửa lại" };
    window.sessionStorage.setItem(
      buildRecoveryStorageKey(TENANT, USER, "COMPENSATE_STOCK", "comp-tx-hidden"),
      JSON.stringify({
        schemaVersion: 1,
        tenantId: TENANT,
        userId: USER,
        operationType: "COMPENSATE_STOCK",
        resourceScopeId: "comp-tx-hidden",
        requestKey: "comp-key-1",
        payloadHash: canonicalHash(compPayload),
        canonicalPayload: compPayload,
        summaryLabel: "Bù PK-OUT-000099",
        startedAt: "2026-12-14T10:00:00Z",
        status: "UNCERTAIN_LOCKED",
      }),
    );

    const calledUrls: { method: string; url: string; body?: string; key?: string | null }[] = [];
    let ledgerCalls = 0;

    globalThis.fetch = vi.fn(async (input, init) => {
      const url = typeof input === "string" ? input : input.toString();
      const method = init?.method ?? "GET";
      calledUrls.push({
        method,
        url,
        body: typeof init?.body === "string" ? init.body : undefined,
        key:
          init?.headers instanceof Headers
            ? init.headers.get("Idempotency-Key")
            : (init?.headers as Record<string, string> | undefined)?.["Idempotency-Key"] ?? null,
      });

      if (url.startsWith("/api/inventory/ledger/stock")) {
        ledgerCalls += 1;
        if (ledgerCalls >= 2) {
          // Simulate refresh error AFTER lookup SUCCEEDED!
          return jsonRes(
            { code: "TEMP", rejectionClass: "TRANSIENT_OR_UNCERTAIN", message: "Refresh lỗi tạm thời" },
            503,
          );
        }
        // Original row already compensated & Bù button hidden!
        return jsonRes({
          items: [
            {
              transactionId: "tx-hidden",
              productId: "prod-1",
              sku: "SP000001",
              productName: "Trà xanh",
              movementType: "STOCK_OUT",
              deltaQuantity: -3,
              beforeOnHand: 10,
              afterOnHand: 7,
              beforeReserved: 0,
              afterReserved: 0,
              unitCode: "chai",
              quantityScale: 0,
              voucherId: "v-99",
              voucherCode: "PK-OUT-000099",
              voucherType: "STOCK_OUT",
              sourceName: null,
              note: null,
              isInitialStock: false,
              reasonCode: "DAMAGED",
              reasonDetail: "Hỏng",
              compensatesTransactionId: null,
              compensatedByTransactionId: "tx-comp-done",
              compensatedByTransactionIds: ["tx-comp-done"],
              canCompensate: false,
              referenceId: "v-99",
              referenceType: "VOUCHER",
              actorUserId: USER,
              sourceService: "inventory-service",
              createdAt: "2026-12-14T10:00:00Z",
            },
          ],
          page: 0,
          size: 20,
          totalElements: 1,
          totalPages: 1,
        });
      }

      if (url === "/api/inventory/operations/COMPENSATE_STOCK/comp-key-1") {
        return jsonRes({
          operationType: "COMPENSATE_STOCK",
          requestKey: "comp-key-1",
          status: "SUCCEEDED",
          resourceId: "tx-comp-done",
          resourceCode: null,
          errorCode: null,
          rejectionClass: null,
          errorMessage: null,
          updatedAt: "2026-12-14T10:05:00Z",
        });
      }
      return jsonRes({}, 404);
    });

    const notifications: string[] = [];
    render(
      <StockLedgerTab
        tenantId={TENANT}
        userId={USER}
        isOwner={true}
        onClearProductFilter={() => {}}
        onNotify={(m) => notifications.push(m)}
      />,
    );

    // Pending operation is directly visible even though "Bù giao dịch" button is hidden on row
    expect(await screen.findByText("Bù PK-OUT-000099")).toBeTruthy();
    expect(screen.queryByText("Bù giao dịch")).toBeNull();
    // No auto-POST on reload
    expect(calledUrls.filter((c) => c.method === "POST")).toHaveLength(0);

    // User clicks "Kiểm tra kết quả" directly from PendingOperationsPanel
    fireEvent.click(screen.getByRole("button", { name: "Kiểm tra kết quả" }));

    // Pending comp op is resolved & cleared, AND refresh error is shown independently without re-locking comp!
    await waitFor(() => {
      expect(screen.queryByText("Bù PK-OUT-000099")).toBeNull();
    });
    expect(await screen.findByText(/Đã đối chiếu xong thao tác/i)).toBeTruthy();
    expect(screen.getByRole("button", { name: "Tải lại danh sách" })).toBeTruthy();
    expect(window.sessionStorage.getItem(buildRecoveryStorageKey(TENANT, USER, "COMPENSATE_STOCK", "comp-tx-hidden"))).toBeNull();
  });

});
