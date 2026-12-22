import { VoucherDrawer } from "@/features/inventory/voucher-drawer";
import React from "react";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { buildRecoveryStorageKey, canonicalHash } from "@/lib/submission-guard";
import { ProductCatalogTab } from "@/features/products/product-tab";
import { InventoryBalanceTab } from "@/features/inventory/balance-tab";
import { StockLedgerTab } from "@/features/inventory/ledger-tab";
import type { CategoryRecord, InventoryBalanceView, LedgerEntryView, ProductView } from "@/types/product-inventory";

const TENANT = "00000000-0000-0000-0000-000000000001";
const USER = "00000000-0000-0000-0000-000000000002";

const CATS: CategoryRecord[] = [
  {
    categoryId: "cat-1",
    categoryName: "Đồ uống",
    status: "ACTIVE",
    createdAt: "2026-12-10T00:00:00Z",
    updatedAt: "2026-12-10T00:00:00Z",
  },
];

function makeLegacyProduct(overrides: Partial<ProductView> = {}): ProductView {
  return {
    productId: "prod-leg-1",
    tenantId: TENANT,
    categoryId: "cat-1",
    categoryName: "Đồ uống",
    sku: "SP000001",
    barcode: null,
    productName: "Sản phẩm Legacy",
    unitCode: "chai",
    quantityScale: 0,
    sellingPrice: 12000,
    currency: "VND",
    status: "ACTIVE",
    version: 2,
    priceUpdatedAt: "2026-12-10T00:00:00Z",
    modifiedBy: USER,
    createdAt: "2026-12-10T00:00:00Z",
    updatedAt: "2026-12-10T00:00:00Z",
    initialStockIntentType: null,
    initialStockStatus: null,
    initialQuantity: null,
    inventoryVoucherId: null,
    initialStockLastError: null,
    ...overrides,
  };
}

function makeBalance(overrides: Partial<InventoryBalanceView> = {}): InventoryBalanceView {
  return {
    productId: "prod-1",
    sku: "SP000001",
    barcode: null,
    productName: "Trà xanh",
    unitCode: "chai",
    quantityScale: 0,
    productStatus: "ACTIVE",
    balanceInitialized: true,
    onHandQuantity: 10,
    reservedQuantity: 2,
    availableQuantity: 8,
    minimumQuantity: 5,
    stockStatus: "NORMAL",
    isUnderThreshold: false,
    balanceVersion: 1,
    updatedAt: "2026-12-14T10:00:00Z",
    activeCountLocked: false,
    ...overrides,
  };
}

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

  it("INV-10 shows the latest A in preview and accepts a corrected quantity", async () => {
    const product = makeBalance({ sku: "SP000021", reservedQuantity: 0, availableQuantity: 10 });
    const posted: unknown[] = [];
    globalThis.fetch = vi.fn(async (input, init) => {
      const url = String(input);
      if (url.includes("/scan?")) return jsonRes(product);
      if (url.endsWith("/balances/prod-1")) return jsonRes({ ...product, reservedQuantity: 3, availableQuantity: 7 });
      if (url.endsWith("/vouchers/stock-out")) {
        posted.push(JSON.parse(String(init?.body)));
        return jsonRes({ code: "VOUCHER_REJECTED", message: "Kiểm tra phiếu",
          rejectionClass: "DEFINITIVE_BUSINESS_REJECTION", lineErrors: [{ productId: "prod-1", lineIndex: 0,
            code: "INSUFFICIENT_AVAILABLE_STOCK", availableQuantity: 7, message: "Thiếu hàng" }] }, 409);
      }
      throw new Error(url);
    });
    render(<VoucherDrawer tenantId={TENANT} userId={USER} mode="stock-out"
      onClose={vi.fn()} onCreated={vi.fn()} onNotify={vi.fn()} />);
    const scan = screen.getByPlaceholderText("Quét barcode...");
    fireEvent.change(scan, { target: { value: "0021" } });
    fireEvent.keyDown(scan, { key: "Enter" });
    fireEvent.change(await screen.findByLabelText("Số lượng cho Trà xanh"), { target: { value: "8" } });
    fireEvent.click(screen.getByText("Xem trước phiếu"));
    fireEvent.click(screen.getByText("Xác nhận ghi sổ xuất"));
    expect(await screen.findByText("SP000021 chỉ còn khả dụng 7, bạn đang yêu cầu xuất 8.")).toBeTruthy();
    expect(await screen.findByText(/Khả dụng 7/)).toBeTruthy();
    fireEvent.click(screen.getByText("Quay lại chỉnh sửa"));
    const qty = screen.getByLabelText("Số lượng cho Trà xanh") as HTMLInputElement;
    expect(qty.value).toBe("8");
    fireEvent.change(qty, { target: { value: "7" } });
    fireEvent.click(screen.getByText("Xem trước phiếu"));
    expect((screen.getByText("Xác nhận ghi sổ xuất") as HTMLButtonElement).disabled).toBe(false);
    expect(posted).toEqual([expect.objectContaining({ reasonCode: "INTERNAL_USE" })]);
  });

  it("D7-01: renders legacy products (null intent fields) alongside failed-intent products without showing retry for legacy or inventing stock", async () => {
    const legacy = makeLegacyProduct();
    const failedNew = makeLegacyProduct({
      productId: "prod-fail-2",
      sku: "SP000002",
      productName: "Sản phẩm Lỗi Tồn Đầu",
      initialStockIntentType: "POSITIVE_INITIAL_STOCK",
      initialStockStatus: "FAILED",
      initialQuantity: 7,
      initialStockLastError: "Lỗi trước đó",
    });

    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.startsWith("/api/categories")) return jsonRes(CATS);
      if (url.startsWith("/api/products/prod-leg-1")) {
        return jsonRes({ product: legacy, recentChanges: [] });
      }
      if (url.startsWith("/api/products")) {
        return jsonRes({ items: [legacy, failedNew], page: 0, size: 20, totalElements: 2, totalPages: 1 });
      }
      return jsonRes({}, 404);
    });

    render(
      <ProductCatalogTab
        tenantId={TENANT}
        userId={USER}
        permissions={["product.read", "product.manage", "inventory.stock_in"]}
        onNotify={() => {}}
      />,
    );

    const legacyCell = await screen.findByText("Sản phẩm Legacy");
    const legacyRow = legacyCell.closest("tr")!;
    expect(within(legacyRow).getByText("Không có (SP cũ)")).toBeTruthy();
    expect(within(legacyRow).queryByText("Thử lại")).toBeNull();

    const failedCell = screen.getByText("Sản phẩm Lỗi Tồn Đầu");
    const failedRow = failedCell.closest("tr")!;
    expect(within(failedRow).getByText("Không thành công")).toBeTruthy();
    expect(within(failedRow).getByText("Thử lại")).toBeTruthy();

    // Open detail of legacy product
    fireEvent.click(within(legacyRow).getByText("Chi tiết"));
    expect(await screen.findByText(/Không áp dụng \(sản phẩm tạo trước Product 002\)/)).toBeTruthy();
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

    // Open detail of service transaction -> displays Hệ thống (Bán hàng), never raw null
    const svcRow = svcRowText.closest("tr")!;
    fireEvent.click(within(svcRow).getByText("Chi tiết"));
    expect(await screen.findByText(/Hệ thống \(Bán hàng\)/)).toBeTruthy();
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

  it("D7-05: supports multiple concurrent pending ops on UPDATE_PRODUCT & UPDATE_THRESHOLD and sends exact original payload on manual retry without changing key", async () => {
    const updateProdPayload = { expectedVersion: 1, productName: "Tên gốc", sellingPrice: 15000 };
    const thrPayload = { productId: "prod-1", minimumQuantity: 8 };
    window.sessionStorage.setItem(
      buildRecoveryStorageKey(TENANT, USER, "UPDATE_PRODUCT", "update-prod-1"),
      JSON.stringify({
        schemaVersion: 1,
        tenantId: TENANT,
        userId: USER,
        operationType: "UPDATE_PRODUCT",
        resourceScopeId: "update-prod-1",
        requestKey: "upd-key-1",
        payloadHash: canonicalHash(updateProdPayload),
        canonicalPayload: updateProdPayload,
        summaryLabel: "Cập nhật SP000001",
        startedAt: "2026-12-14T10:00:00Z",
        status: "UNCERTAIN_LOCKED",
      }),
    );
    window.sessionStorage.setItem(
      buildRecoveryStorageKey(TENANT, USER, "CREATE_CATEGORY", "create-category"),
      JSON.stringify({
        schemaVersion: 1,
        tenantId: TENANT,
        userId: USER,
        operationType: "CREATE_CATEGORY",
        resourceScopeId: "create-category",
        requestKey: "cat-key-2",
        payloadHash: canonicalHash({ categoryName: "Gia vị" }),
        canonicalPayload: { categoryName: "Gia vị" },
        summaryLabel: "Tạo danh mục Gia vị",
        startedAt: "2026-12-14T10:01:00Z",
        status: "UNCERTAIN_LOCKED",
      }),
    );
    window.sessionStorage.setItem(
      buildRecoveryStorageKey(TENANT, USER, "UPDATE_THRESHOLD", "thr-prod-1"),
      JSON.stringify({
        schemaVersion: 1,
        tenantId: TENANT,
        userId: USER,
        operationType: "UPDATE_THRESHOLD",
        resourceScopeId: "thr-prod-1",
        requestKey: "thr-key-3",
        payloadHash: canonicalHash(thrPayload),
        canonicalPayload: thrPayload,
        summaryLabel: "Ngưỡng tối thiểu SP000001",
        startedAt: "2026-12-14T10:02:00Z",
        status: "UNCERTAIN_LOCKED",
      }),
    );

    const writeCalls: { url: string; body: string; key: string | null }[] = [];
    // Notice DB product now has version 9 (different from original expectedVersion 1)
    const newerProduct = makeLegacyProduct({ productId: "prod-1", version: 9 });

    globalThis.fetch = vi.fn(async (input, init) => {
      const url = typeof input === "string" ? input : input.toString();
      const method = init?.method ?? "GET";
      if (method !== "GET") {
        const hdrs = new Headers(init?.headers);
        writeCalls.push({
          url,
          body: typeof init?.body === "string" ? init.body : "",
          key: hdrs.get("Idempotency-Key"),
        });
      }
      if (url.startsWith("/api/categories")) return jsonRes(CATS);
      if (url.startsWith("/api/products/prod-1") && method === "PUT") return jsonRes(newerProduct);
      if (url.startsWith("/api/products")) {
        return jsonRes({ items: [newerProduct], page: 0, size: 20, totalElements: 1, totalPages: 1 });
      }
      if (url.startsWith("/api/inventory/balances/prod-1/threshold") && method === "PUT") {
        return jsonRes(makeBalance({ minimumQuantity: 8 }));
      }
      if (url.startsWith("/api/inventory/balances")) {
        return jsonRes({
          items: [makeBalance()],
          page: 0,
          size: 20,
          totalElements: 1,
          totalPages: 1,
          fetchedAt: "2026-12-14T10:00:00Z",
        });
      }
      return jsonRes({}, 404);
    });

    // 1. ProductCatalogTab shows BOTH UPDATE_PRODUCT and CREATE_CATEGORY pending items
    render(
      <ProductCatalogTab
        tenantId={TENANT}
        userId={USER}
        permissions={["product.read", "product.manage"]}
        onNotify={() => {}}
      />,
    );

    expect(await screen.findByText("Cập nhật SP000001")).toBeTruthy();
    expect(screen.getByText("Tạo danh mục Gia vị")).toBeTruthy();
    expect(writeCalls).toHaveLength(0);

    // Retry UPDATE_PRODUCT manually -> sends exact canonicalPayload (expectedVersion: 1, NOT 9!) and upd-key-1
    const updateCard = screen.getByText("Cập nhật SP000001").closest("div.row.between") as HTMLElement;
    fireEvent.click(within(updateCard).getByRole("button", { name: "Thử lại đúng lệnh cũ" }));

    await waitFor(() => {
      expect(screen.queryByText("Cập nhật SP000001")).toBeNull();
    });
    // CREATE_CATEGORY remains intact while UPDATE_PRODUCT cleared
    expect(screen.getByText("Tạo danh mục Gia vị")).toBeTruthy();
    expect(writeCalls[0].url).toBe("/api/products/prod-1");
    expect(writeCalls[0].key).toBe("upd-key-1");
    expect(JSON.parse(writeCalls[0].body)).toEqual(updateProdPayload);

    cleanup();

    // 2. InventoryBalanceTab shows UPDATE_THRESHOLD & retries exact key
    render(
      <InventoryBalanceTab
        tenantId={TENANT}
        userId={USER}
        isOwner={true}
        permissions={["inventory.read", "inventory.threshold.manage"]}
        onInspectLedger={() => {}}
        onNotify={() => {}}
      />,
    );
    expect(await screen.findByText("Ngưỡng tối thiểu SP000001")).toBeTruthy();
    const thrCard = screen.getByText("Ngưỡng tối thiểu SP000001").closest("div.row.between") as HTMLElement;
    fireEvent.click(within(thrCard).getByRole("button", { name: "Thử lại đúng lệnh cũ" }));
    await waitFor(() => {
      expect(screen.queryByText("Ngưỡng tối thiểu SP000001")).toBeNull();
    });
    expect(writeCalls[1].url).toBe("/api/inventory/balances/prod-1/threshold");
    expect(writeCalls[1].key).toBe("thr-key-3");
  });
});
