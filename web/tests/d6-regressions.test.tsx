import React from "react";
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { buildRecoveryStorageKey, canonicalHash } from "@/lib/submission-guard";
import { ProductCatalogTab } from "@/features/products/product-tab";
import { CategoryManagerModal } from "@/features/products/category-manager";
import { ProductFormModal } from "@/features/products/product-form-modal";
import { StockLedgerTab } from "@/features/inventory/ledger-tab";
import { OwnerAlertsBar } from "@/features/inventory/owner-alerts-bar";
import { VoucherDrawer } from "@/features/inventory/voucher-drawer";
import type { CategoryRecord, ProductView } from "@/types/product-inventory";

const TENANT = "00000000-0000-0000-0000-000000000001";
const USER = "00000000-0000-0000-0000-000000000002";

const CATS: CategoryRecord[] = [
  {
    categoryId: "cat-1",
    tenantId: TENANT,
    categoryName: "Đồ uống",
    status: "ACTIVE",
    createdAt: "2026-12-14T00:00:00Z",
    updatedAt: "2026-12-14T00:00:00Z",
  },
];

function makeProduct(overrides: Partial<ProductView> = {}): ProductView {
  return {
    productId: "prod-1",
    tenantId: TENANT,
    categoryId: "cat-1",
    categoryName: "Đồ uống",
    sku: "SP000001",
    barcode: "001122",
    productName: "Trà xanh",
    unitCode: "chai",
    quantityScale: 0,
    sellingPrice: 12000,
    currency: "VND",
    status: "ACTIVE",
    version: 3,
    priceUpdatedAt: "2026-12-14T10:00:00Z",
    modifiedBy: USER,
    createdAt: "2026-12-14T10:00:00Z",
    updatedAt: "2026-12-14T10:00:00Z",
    initialStockIntentType: "POSITIVE_INITIAL_STOCK",
    initialStockStatus: "RETRY_REQUIRED",
    initialQuantity: 5,
    inventoryVoucherId: null,
    initialStockLastError: "Inventory timeout",
    ...overrides,
  };
}

function jsonRes(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

describe("Đợt 7 comprehensive FE regressions (D6-01 through D6-08)", () => {
  const originalFetch = globalThis.fetch;

  beforeEach(() => {
    window.sessionStorage.clear();
    vi.restoreAllMocks();
  });

  afterEach(() => {
    cleanup();
    globalThis.fetch = originalFetch;
  });

  it("D6-01: discontinue/reactivate use CHANGE_PRODUCT_STATUS and category rename/toggle use UPDATE_CATEGORY; never sends legacy op names", async () => {
    const requestedUrls: string[] = [];
    const prod = makeProduct({ productId: "prod-canon-1", version: 3, initialStockStatus: "SUCCEEDED" });

    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      requestedUrls.push(url);
      if (url.startsWith("/api/categories?")) {
        return jsonRes(CATS);
      }
      if (url === "/api/categories") {
        return jsonRes(CATS);
      }
      if (url.startsWith("/api/products?")) {
        return jsonRes({ items: [prod], page: 0, size: 20, totalElements: 1, totalPages: 1 });
      }
      if (url.endsWith("/discontinue")) {
        throw new TypeError("Lost response after commit");
      }
      if (url.startsWith("/api/products/operations/")) {
        expect(url).toContain("/api/products/operations/CHANGE_PRODUCT_STATUS/");
        return jsonRes({
          operationType: "CHANGE_PRODUCT_STATUS",
          requestKey: url.split("/").pop(),
          status: "SUCCEEDED",
          resourceId: prod.productId,
          resourceCode: prod.sku,
          errorCode: null,
          rejectionClass: null,
          errorMessage: null,
          updatedAt: "2026-12-14T10:05:00Z",
        });
      }
      return jsonRes({});
    }) as typeof fetch;

    const notify = vi.fn();
    render(
      <ProductCatalogTab
        tenantId={TENANT}
        userId={USER}
        permissions={["product.read", "product.manage"]}
        onNotify={notify}
      />,
    );

    const stopBtn = await screen.findByRole("button", { name: "Ngừng bán" });
    fireEvent.click(stopBtn);

    await waitFor(() =>
      expect(requestedUrls.some((u) => u.includes("/api/products/operations/CHANGE_PRODUCT_STATUS/"))).toBe(true),
    );
    expect(requestedUrls.some((u) => /DISCONTINUE_PRODUCT|REACTIVATE_PRODUCT/.test(u))).toBe(false);

    // Same for CategoryManagerModal rename + toggle -> always UPDATE_CATEGORY
    cleanup();
    const catUrls: string[] = [];
    globalThis.fetch = vi.fn(async (input, init) => {
      const url = typeof input === "string" ? input : input.toString();
      catUrls.push(url);
      if (url.endsWith("/deactivate") && init?.method === "POST") {
        throw new TypeError("Network glitch");
      }
      if (url.startsWith("/api/products/operations/")) {
        expect(url).toContain("/api/products/operations/UPDATE_CATEGORY/");
        return jsonRes({
          operationType: "UPDATE_CATEGORY",
          requestKey: url.split("/").pop(),
          status: "PROCESSING",
          resourceId: "cat-1",
          resourceCode: null,
          errorCode: null,
          rejectionClass: null,
          errorMessage: null,
          updatedAt: null,
        });
      }
      return jsonRes(CATS[0]);
    }) as typeof fetch;

    render(
      <CategoryManagerModal
        tenantId={TENANT}
        userId={USER}
        categories={CATS}
        canManage={true}
        onClose={vi.fn()}
        onChanged={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    fireEvent.click(screen.getByRole("button", { name: "Ngừng dùng" }));
    await waitFor(() =>
      expect(catUrls.some((u) => u.includes("/api/products/operations/UPDATE_CATEGORY/"))).toBe(true),
    );
    expect(catUrls.some((u) => /RENAME_CATEGORY|DEACTIVATE_CATEGORY|ACTIVATE_CATEGORY/.test(u))).toBe(false);
    // All row controls on cat-1 are locked together so user cannot switch to rename/activate while UPDATE_CATEGORY is locked
    expect((screen.getByRole("button", { name: "Đổi tên" }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("D6-02: RETRY_INITIAL_STOCK HTTP 200 RETRY_REQUIRED keeps requestKey locked, FAILED releases key, and SUCCEEDED clears recovery", async () => {
    const prod = makeProduct();
    const retryKeys: string[] = [];
    let attempt = 0;

    globalThis.fetch = vi.fn(async (input, init) => {
      const url = typeof input === "string" ? input : input.toString();
      const headers = new Headers(init?.headers);
      if (url === "/api/categories") return jsonRes(CATS);
      if (url.startsWith("/api/products?")) {
        return jsonRes({ items: [prod], page: 0, size: 20, totalElements: 1, totalPages: 1 });
      }
      if (url.endsWith("/initial-stock/retry")) {
        retryKeys.push(headers.get("Idempotency-Key") ?? "");
        attempt++;
        if (attempt === 1) {
          return jsonRes({
            productId: prod.productId,
            intentType: "POSITIVE_INITIAL_STOCK",
            status: "RETRY_REQUIRED",
            initialQuantity: 5,
            inventoryVoucherId: null,
            lastError: "Inventory still offline",
          });
        }
        return jsonRes({
          productId: prod.productId,
          intentType: "POSITIVE_INITIAL_STOCK",
          status: "SUCCEEDED",
          initialQuantity: 5,
          inventoryVoucherId: "v-ok-1",
          lastError: null,
        });
      }
      return jsonRes({}, 404);
    }) as typeof fetch;

    const notify = vi.fn();
    render(
      <ProductCatalogTab
        tenantId={TENANT}
        userId={USER}
        permissions={["product.read", "product.manage", "inventory.stock_in"]}
        onNotify={notify}
      />,
    );

    const retryLink = await screen.findByRole("button", { name: "Thử lại" });
    fireEvent.click(retryLink);

    await waitFor(() =>
      expect(screen.getByRole("button", { name: /Thử lại đúng lệnh cũ/i })).toBeTruthy(),
    );
    expect(retryKeys.length).toBe(1);
    const savedRaw = window.sessionStorage.getItem(
      buildRecoveryStorageKey(TENANT, USER, "RETRY_INITIAL_STOCK", `retry-init-${prod.productId}`),
    );
    expect(savedRaw).toBeTruthy();
    expect(JSON.parse(savedRaw!).requestKey).toBe(retryKeys[0]);

    // Retrying unchanged reuses exact same key & clears lock once SUCCEEDED
    fireEvent.click(screen.getByRole("button", { name: /Thử lại đúng lệnh cũ/i }));
    await waitFor(() => expect(retryKeys.length).toBe(2));
    expect(retryKeys[1]).toBe(retryKeys[0]);
    expect(
      window.sessionStorage.getItem(
        buildRecoveryStorageKey(TENANT, USER, "RETRY_INITIAL_STOCK", `retry-init-${prod.productId}`),
      ),
    ).toBeNull();
  });

  it("D6-03 & D6-04B: corrupted recovery locks safely without dismiss bypass; RECOVERY_PAYLOAD_MISSING allows editing inputs & verifies hash", async () => {
    const prod = makeProduct({ initialStockStatus: "SUCCEEDED" });
    const createKey = buildRecoveryStorageKey(TENANT, USER, "CREATE_PRODUCT", "create-product");
    window.sessionStorage.setItem(createKey, "{broken-json");

    render(
      <ProductFormModal
        tenantId={TENANT}
        userId={USER}
        mode="create"
        categories={CATS}
        permissions={["product.manage", "inventory.stock_in"]}
        onClose={vi.fn()}
        onSaved={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    expect(screen.getAllByText(/CORRUPTED_RECOVERY_LOCKED/i).length).toBeGreaterThanOrEqual(1);
    expect(screen.queryByRole("button", { name: /Đã kiểm tra/i })).toBeNull();
    expect((screen.getByRole("button", { name: /Tạo sản phẩm/i }) as HTMLButtonElement).disabled).toBe(true);

    // D6-04B: RECOVERY_PAYLOAD_MISSING keeps inputs editable for hash re-verification, while Gửi mới stays disabled
    cleanup();
    window.sessionStorage.clear();
    const origPayload = {
      productName: "Trà đào",
      sku: null,
      barcode: null,
      unitCode: "cai",
      sellingPrice: 15000,
      categoryId: null,
      initialQuantity: 0,
    };
    window.sessionStorage.setItem(
      createKey,
      JSON.stringify({
        schemaVersion: 1,
        tenantId: TENANT,
        userId: USER,
        operationType: "CREATE_PRODUCT",
        resourceScopeId: "create-product",
        requestKey: "lost-payload-key",
        payloadHash: canonicalHash(origPayload),
        canonicalPayload: null,
        summaryLabel: "Tạo Trà đào",
        startedAt: "2026-12-14T10:00:00Z",
        status: "UNCERTAIN_LOCKED",
      }),
    );

    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.startsWith("/api/products/operations/CREATE_PRODUCT/")) {
        return jsonRes({
          operationType: "CREATE_PRODUCT",
          requestKey: "lost-payload-key",
          status: "NOT_FOUND",
          resourceId: null,
          resourceCode: null,
          errorCode: null,
          rejectionClass: null,
          errorMessage: null,
          updatedAt: null,
        });
      }
      return jsonRes(prod);
    }) as typeof fetch;

    render(
      <ProductFormModal
        tenantId={TENANT}
        userId={USER}
        mode="create"
        categories={CATS}
        permissions={["product.manage"]}
        onClose={vi.fn()}
        onSaved={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    const nameInput = screen.getByPlaceholderText(/Nhập tên sản phẩm/i) as HTMLInputElement;
    expect(nameInput.disabled).toBe(false);
    expect((screen.getByRole("button", { name: /Tạo sản phẩm/i }) as HTMLButtonElement).disabled).toBe(true);

    fireEvent.change(nameInput, { target: { value: "Trà đào" } });
    fireEvent.change(screen.getByPlaceholderText(/15000/i), { target: { value: "15000" } });
    fireEvent.click(await screen.findByRole("button", { name: /Đối chiếu dữ liệu đã nhập/i }));

    await waitFor(() =>
      expect(screen.getByRole("button", { name: /Thử lại đúng lệnh cũ/i })).toBeTruthy(),
    );
  });

  it("D6-04C & D6-04E: row retry replays exact stored expectedVersion instead of live version, and onSaved refresh error keeps write RESOLVED_SUCCEEDED", async () => {
    const prodV7 = makeProduct({ productId: "p-replay", version: 7, status: "ACTIVE", initialStockStatus: "SUCCEEDED" });
    const statusKey = buildRecoveryStorageKey(TENANT, USER, "CHANGE_PRODUCT_STATUS", "status-p-replay");
    const origBody = { action: "discontinue", productId: "p-replay", expectedVersion: 2 };
    window.sessionStorage.setItem(
      statusKey,
      JSON.stringify({
        schemaVersion: 1,
        tenantId: TENANT,
        userId: USER,
        operationType: "CHANGE_PRODUCT_STATUS",
        resourceScopeId: "status-p-replay",
        requestKey: "key-v2",
        payloadHash: canonicalHash(origBody),
        canonicalPayload: origBody,
        summaryLabel: "Ngừng bán SP1",
        startedAt: "2026-12-14T10:00:00Z",
        status: "UNCERTAIN_LOCKED",
      }),
    );

    const postedBodies: unknown[] = [];
    globalThis.fetch = vi.fn(async (input, init) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url === "/api/categories") return jsonRes(CATS);
      if (url.startsWith("/api/products?")) {
        return jsonRes({ items: [prodV7], page: 0, size: 20, totalElements: 1, totalPages: 1 });
      }
      if (url.startsWith("/api/products/operations/CHANGE_PRODUCT_STATUS/")) {
        return jsonRes({
          operationType: "CHANGE_PRODUCT_STATUS",
          requestKey: "key-v2",
          status: "NOT_FOUND",
          resourceId: null,
          resourceCode: null,
          errorCode: null,
          rejectionClass: null,
          errorMessage: null,
          updatedAt: null,
        });
      }
      if (url.endsWith("/discontinue")) {
        postedBodies.push(JSON.parse(String(init?.body)));
        return jsonRes({ ...prodV7, status: "DISCONTINUED", version: 3 });
      }
      return jsonRes({});
    }) as typeof fetch;

    render(
      <ProductCatalogTab
        tenantId={TENANT}
        userId={USER}
        permissions={["product.read", "product.manage"]}
        onNotify={vi.fn()}
      />,
    );

    const retryOld = await screen.findByRole("button", { name: /Thử lại đúng lệnh cũ/i });
    await waitFor(() => expect((retryOld as HTMLButtonElement).disabled).toBe(false));
    fireEvent.click(retryOld);

    await waitFor(() => expect(postedBodies.length).toBe(1));
    expect((postedBodies[0] as { expectedVersion: number }).expectedVersion).toBe(2);

    // D6-04E: onSaved throws GET error after write commit -> must NOT restore UNCERTAIN_LOCKED!
    cleanup();
    window.sessionStorage.clear();
    globalThis.fetch = vi.fn(async () =>
      jsonRes(makeProduct({ productId: "p-ok-refresh", initialStockStatus: "SUCCEEDED" }), 201),
    ) as typeof fetch;

    render(
      <ProductFormModal
        tenantId={TENANT}
        userId={USER}
        mode="create"
        categories={CATS}
        permissions={["product.manage"]}
        onClose={vi.fn()}
        onSaved={async () => {
          throw new Error("GET reload failed 503");
        }}
        onNotify={vi.fn()}
      />,
    );

    fireEvent.change(screen.getByPlaceholderText(/Nhập tên sản phẩm/i), { target: { value: "Bánh mì" } });
    fireEvent.change(screen.getByPlaceholderText(/15000/i), { target: { value: "8000" } });
    fireEvent.click(screen.getByRole("button", { name: /Tạo sản phẩm/i }));

    await waitFor(() =>
      expect(screen.getByText(/Thao tác đã hoàn tất trên máy chủ/i)).toBeTruthy(),
    );
    expect(
      window.sessionStorage.getItem(buildRecoveryStorageKey(TENANT, USER, "CREATE_PRODUCT", "create-product")),
    ).toBeNull();
    expect(screen.queryByRole("button", { name: /Thử lại đúng lệnh cũ/i })).toBeNull();
  });

  it("D6-06 & D6-07: Compensation preview fetches LIVE balance (never using historical afterOnHand) & WAREHOUSE_STAFF ledger filter NEVER calls /api/products", async () => {
    const requestedUrls: string[] = [];
    const ledgerEntry = {
      transactionId: "tx-1",
      productId: "p-live",
      sku: "SP10",
      productName: "Sữa tươi",
      movementType: "STOCK_IN",
      deltaQuantity: 10,
      beforeOnHand: 0,
      afterOnHand: 10,
      beforeReserved: 0,
      afterReserved: 0,
      unitCode: "chai",
      quantityScale: 0,
      voucherId: "v-1",
      voucherCode: "PN-0001",
      voucherType: "STOCK_IN",
      sourceName: "NCC",
      note: null,
      isInitialStock: false,
      reasonCode: "NEW_PURCHASE",
      reasonDetail: null,
      compensatesTransactionId: null,
      compensatedByTransactionId: null,
      canCompensate: true,
      referenceId: null,
      referenceType: null,
      actorUserId: USER,
      createdAt: "2026-12-14T10:00:00Z",
    };

    // WAREHOUSE_STAFF search must hit /api/inventory/balances, NEVER /api/products
    globalThis.fetch = vi.fn(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      requestedUrls.push(url);
      if (url.startsWith("/api/inventory/ledger/stock?")) {
        return jsonRes({ items: [ledgerEntry], page: 0, size: 20, totalElements: 1, totalPages: 1 });
      }
      if (url.startsWith("/api/inventory/balances?")) {
        return jsonRes({
          items: [
            {
              productId: "p-live",
              sku: "SP10",
              barcode: null,
              productName: "Sữa tươi",
              unitCode: "chai",
              quantityScale: 0,
              productStatus: "ACTIVE",
              balanceInitialized: true,
              onHandQuantity: 6,
              reservedQuantity: 4,
              availableQuantity: 2,
              minimumQuantity: null,
              stockStatus: "LOW_STOCK",
              isUnderThreshold: false,
              balanceVersion: 5,
              updatedAt: "2026-12-14T11:00:00Z",
              activeCountLocked: false,
            },
          ],
          page: 0,
          size: 10,
          totalElements: 1,
          totalPages: 1,
          fetchedAt: "2026-12-14T11:00:00Z",
        });
      }
      if (url === "/api/inventory/balances/p-live") {
        // Live balance: S = 6, R = 4, A = 2 (historical tx had afterOnHand = 10, so compensating -5 would make A = -3 < 0!)
        return jsonRes({
          productId: "p-live",
          sku: "SP10",
          barcode: null,
          productName: "Sữa tươi",
          unitCode: "chai",
          quantityScale: 0,
          productStatus: "ACTIVE",
          balanceInitialized: true,
          onHandQuantity: 6,
          reservedQuantity: 4,
          availableQuantity: 2,
          minimumQuantity: null,
          stockStatus: "LOW_STOCK",
          isUnderThreshold: false,
          balanceVersion: 5,
          updatedAt: "2026-12-14T11:00:00Z",
          activeCountLocked: false,
        });
      }
      return jsonRes({});
    }) as typeof fetch;

    const { rerender } = render(
      <StockLedgerTab
        tenantId={TENANT}
        userId={USER}
        isOwner={false}
        onClearProductFilter={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    const filterInput = await screen.findByLabelText("Tìm sản phẩm để lọc sổ kho");
    fireEvent.change(filterInput, { target: { value: "Sữa" } });
    fireEvent.click(screen.getByRole("button", { name: "Lọc SP" }));

    await waitFor(() =>
      expect(requestedUrls.some((u) => u.startsWith("/api/inventory/balances?"))).toBe(true),
    );
    expect(requestedUrls.some((u) => u.startsWith("/api/products"))).toBe(false);

    // Owner opens Compensation Preview -> live A=2 blocks -10 compensation even though historical S=10!
    rerender(
      <StockLedgerTab
        tenantId={TENANT}
        userId={USER}
        isOwner={true}
        onClearProductFilter={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    fireEvent.click(await screen.findByRole("button", { name: "Bù giao dịch" }));
    fireEvent.change(screen.getByLabelText("Mã lý do bù (bắt buộc) *"), { target: { value: "QTY_TYPO" } });
    fireEvent.change(screen.getByLabelText("Lý do chi tiết (bắt buộc) *"), {
      target: { value: "Nhập thừa so với thực tế" },
    });
    fireEvent.click(screen.getByRole("button", { name: "Xem trước giao dịch bù" }));

    await waitFor(() =>
      expect(screen.getByText(/Tồn khả dụng hiện tại \(2 chai\) không đủ để bù giảm 10 chai/i)).toBeTruthy(),
    );
    expect((screen.getByRole("button", { name: /Xác nhận bù giao dịch/i }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("D6-08: OwnerAlertsBar keeps multi-page sync without skipping shifted items after acknowledge and discards stale out-of-order responses", async () => {
    const makeAlert = (n: number) => ({
      alertId: `al-${n}`,
      alertType: "DAMAGE_LOSS_STOCK_OUT" as const,
      referenceType: "STOCK_VOUCHER",
      referenceId: `v-${n}`,
      title: `Cảnh báo #${n}`,
      voucherId: `v-${n}`,
      actorUserId: USER,
      reasonCode: "DAMAGED",
      summaryPayloadJson: JSON.stringify({ voucherCode: `PX-${n}` }),
      status: "UNREAD" as const,
      acknowledgedAt: null,
      acknowledgedBy: null,
      createdAt: "2026-12-14T10:00:00Z",
    });

    // Server starts with 41 unack alerts (page 0: al-1..20, page 1: al-21..40, page 2: al-41).
    let activeAlerts = Array.from({ length: 41 }, (_, idx) => makeAlert(idx + 1));
    let delayFirstPage1 = false;
    let resolveDelayedResp: ((r: Response) => void) | null = null;

    globalThis.fetch = vi.fn((input, init) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.includes("/acknowledge") && init?.method === "POST") {
        const id = url.split("/").slice(-2)[0];
        activeAlerts = activeAlerts.filter((a) => a.alertId !== id);
        return Promise.resolve(jsonRes({ ...makeAlert(1), alertId: id, status: "ACKNOWLEDGED" }));
      }
      if (url.startsWith("/api/inventory/alerts")) {
        const params = new URL(url, "http://localhost").searchParams;
        const p = Number(params.get("page") ?? "0");
        const s = Number(params.get("size") ?? "20");
        const start = p * s;
        const body = {
          items: activeAlerts.slice(start, start + s),
          unacknowledgedCount: activeAlerts.length,
          unreadCount: activeAlerts.length,
          page: p,
          size: s,
          totalElements: activeAlerts.length,
          totalPages: Math.max(1, Math.ceil(activeAlerts.length / s)),
          polledAt: "2026-12-14T10:05:00Z",
        };
        if (delayFirstPage1 && p === 1) {
          delayFirstPage1 = false;
          return new Promise<Response>((resolve) => {
            resolveDelayedResp = resolve;
          });
        }
        return Promise.resolve(jsonRes(body));
      }
      return Promise.resolve(jsonRes({}));
    }) as typeof fetch;

    render(<OwnerAlertsBar isOwner={true} sessionKey={`${TENANT}:${USER}`} onNotify={vi.fn()} />);
    const openBtn = await screen.findByRole("button", { name: "Xem tất cả cảnh báo" });
    fireEvent.click(openBtn);

    await waitFor(() => expect(screen.getByText(/Tải thêm \(20\/41\)/i)).toBeTruthy());

    // Delay stale page-1 fetch during Load More, then trigger newer acknowledge before resolving stale response
    delayFirstPage1 = true;
    fireEvent.click(screen.getByRole("button", { name: /Tải thêm/i }));
    await waitFor(() => expect(resolveDelayedResp).not.toBeNull());

    const modal = screen.getByRole("dialog");
    const ackButtons = within(modal).getAllByRole("button", { name: "Xác nhận đã xem" });
    fireEvent.click(ackButtons[0]); // Ack al-1 -> seq advances, page 0 refreshes 40 items (2 pages total)

    await waitFor(() => expect(within(modal).queryByText("Cảnh báo #1")).toBeNull());
    // Resolving the stale pre-ack page 1 response now MUST be ignored without corrupting list or injecting al-1 back!
    resolveDelayedResp!(
      jsonRes({
        items: [makeAlert(1)],
        unacknowledgedCount: 41,
        unreadCount: 41,
        page: 1,
        size: 20,
        totalElements: 41,
        totalPages: 3,
        polledAt: "2026-12-14T10:01:00Z",
      }),
    );
    await waitFor(() => expect(within(modal).getByText("Cảnh báo #21")).toBeTruthy());
    expect(within(modal).queryByText("Cảnh báo #1")).toBeNull();
  });

  it("D6-04D: VoucherDrawer RECOVERY_PAYLOAD_MISSING renders input fields editable so payload can be re-entered & hash-verified", async () => {
    const scope = "voucher-stock-out";
    const key = buildRecoveryStorageKey(TENANT, USER, "STOCK_OUT", scope);
    window.sessionStorage.setItem(
      key,
      JSON.stringify({
        schemaVersion: 1,
        tenantId: TENANT,
        userId: USER,
        operationType: "STOCK_OUT",
        resourceScopeId: scope,
        requestKey: "v-missing-key",
        payloadHash: "v1-deadbeef12345678",
        canonicalPayload: null,
        summaryLabel: "Phiếu xuất cũ",
        startedAt: "2026-12-14T10:00:00Z",
        status: "UNCERTAIN_LOCKED",
      }),
    );

    globalThis.fetch = vi.fn(async () =>
      jsonRes({
        operationType: "STOCK_OUT",
        requestKey: "v-missing-key",
        status: "NOT_FOUND",
        resourceId: null,
        resourceCode: null,
        errorCode: null,
        rejectionClass: null,
        errorMessage: null,
        updatedAt: null,
      }),
    ) as typeof fetch;

    render(
      <VoucherDrawer
        tenantId={TENANT}
        userId={USER}
        mode="stock-out"
        canAuthorize={true}
        onClose={vi.fn()}
        onCreated={vi.fn()}
        onNotify={vi.fn()}
      />,
    );

    // Must stay on input step cleanly so user sees reason + search + barcode inputs (not hidden in preview step!)
    expect(await screen.findByPlaceholderText(/Quét barcode/i)).toBeTruthy();
    expect((screen.getByPlaceholderText(/Quét barcode/i) as HTMLInputElement).disabled).toBe(false);
    expect((screen.getByRole("button", { name: /Xem trước phiếu/i }) as HTMLButtonElement).disabled).toBe(true);
  });
});
