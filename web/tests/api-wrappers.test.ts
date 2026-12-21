import { afterEach, describe, expect, it } from "vitest";
import { ApiError } from "@/lib/api-client";
import {
  changeProductStatus,
  createCategory,
  createProduct,
  fetchProductExportRows,
  getProductDetail,
  listCategories,
  lookupProductOperation,
  renameCategory,
  retryInitialStock,
  searchProducts,
  toggleCategoryStatus,
  updateProduct,
} from "@/features/products/api";
import {
  acknowledgeOwnerAlert,
  compensateTransaction,
  createStockInVoucher,
  createStockOutVoucher,
  getBalanceDetail,
  getLedgerTransactionDetail,
  listBalances,
  lookupInventoryOperation,
  pollOwnerAlerts,
  scanInventoryBarcode,
  searchStockLedger,
  updateBalanceThreshold,
} from "@/features/inventory/api";
import {
  approveAdjustment,
  cancelCountSession,
  extendCountSession,
  getActiveCountSession,
  getAdjustmentDetail,
  getCountSessionDetail,
  listAdjustments,
  listCountSessions,
  openCountSession,
  previewCountSession,
  rejectAdjustment,
  submitCountSession,
  withdrawAdjustment,
} from "@/features/inventory/count-api";

const originalFetch = globalThis.fetch;

afterEach(() => {
  globalThis.fetch = originalFetch;
});

async function expectInvalidSchema(fn: () => Promise<unknown>, body: unknown, status = 200) {
  globalThis.fetch = (async () =>
    new Response(JSON.stringify(body), {
      status,
      headers: { "Content-Type": "application/json" },
    })) as typeof fetch;

  try {
    await fn();
    expect.unreachable("Expected ApiError INVALID_RESPONSE_BODY");
  } catch (err) {
    expect(err).toBeInstanceOf(ApiError);
    const apiErr = err as ApiError;
    expect(apiErr.code).toBe("INVALID_RESPONSE_BODY");
    expect(apiErr.rejectionClass).toBe("TRANSIENT_OR_UNCERTAIN");
  }
}

describe("D6-05: runtime response schema validators across ALL Product & Inventory API wrappers", () => {
  it("rejects empty `{}` or missing required contract fields on Product wrappers", async () => {
    await expectInvalidSchema(() => listCategories(), {});
    await expectInvalidSchema(() => createCategory("Đồ uống", "k1"), {});
    await expectInvalidSchema(() => renameCategory("c1", "Mới", "k2"), { categoryId: "c1" });
    await expectInvalidSchema(() => toggleCategoryStatus("c1", "deactivate", "k3"), {});
    await expectInvalidSchema(() => searchProducts({}), { items: "bad" });
    await expectInvalidSchema(() => getProductDetail("p1"), { product: {} });
    await expectInvalidSchema(() => fetchProductExportRows({}), [{ sku: "SP1" }]);
    await expectInvalidSchema(
      () =>
        createProduct(
          {
            productName: "A",
            sku: null,
            barcode: null,
            unitCode: "cai",
            sellingPrice: 1000,
            categoryId: null,
            initialQuantity: 0,
          },
          "k4",
        ),
      { productId: "p1", sku: "SP1" },
      201,
    );
    await expectInvalidSchema(() => updateProduct("p1", { expectedVersion: 1 }, "k5"), {});
    await expectInvalidSchema(() => changeProductStatus("p1", "discontinue", 1, "k6"), {
      productId: "p1",
    });
    await expectInvalidSchema(() => retryInitialStock("p1", "k7"), {
      productId: "other-id",
      intentType: "POSITIVE_INITIAL_STOCK",
      status: "RETRY_REQUIRED",
      initialQuantity: 5,
    });
    await expectInvalidSchema(() => lookupProductOperation("CHANGE_PRODUCT_STATUS", "k8"), {
      operationType: "DISCONTINUE_PRODUCT",
      requestKey: "k8",
      status: "SUCCEEDED",
    });
  });

  it("rejects `{}` or missing required contract fields on Inventory wrappers", async () => {
    await expectInvalidSchema(() => listBalances({}), { items: [] }); // missing page/size/totalPages
    await expectInvalidSchema(() => getBalanceDetail("p1"), {});
    await expectInvalidSchema(() => scanInventoryBarcode("123"), { sku: "SP1" });
    await expectInvalidSchema(() => updateBalanceThreshold("p1", 5, "k1"), {});
    await expectInvalidSchema(
      () =>
        createStockInVoucher(
          { reasonCode: "NEW_PURCHASE", lines: [{ productId: "p1", quantity: 2 }] },
          "k2",
        ),
      { voucherId: "v1", voucherCode: "PN-1", voucherType: "STOCK_IN" }, // missing lines
    );
    await expectInvalidSchema(
      () =>
        createStockOutVoucher(
          { reasonCode: "DAMAGED", lines: [{ productId: "p1", quantity: 1 }] },
          "k3",
        ),
      { voucherId: "v2", lines: [{ productId: "p1" }] }, // missing afterOnHand/afterAvailable/voucherCode
    );
    await expectInvalidSchema(() => searchStockLedger({}), {});
    await expectInvalidSchema(() => getLedgerTransactionDetail("tx-1"), { transactionId: "other" });
    await expectInvalidSchema(
      () =>
        compensateTransaction(
          "tx-1",
          { quantity: 1, reasonCode: "QTY_TYPO", reasonDetail: "Sai" },
          "k4",
        ),
      { originalTransactionId: "tx-other", compensationTransactionId: "tx-2" },
    );
    await expectInvalidSchema(() => pollOwnerAlerts(), { items: [] });
    await expectInvalidSchema(() => acknowledgeOwnerAlert("a1"), { alertId: "other" });
    await expectInvalidSchema(() => lookupInventoryOperation("STOCK_IN", "k5"), {
      operationType: "STOCK_IN",
      requestKey: "wrong-key",
      status: "NOT_FOUND",
    });
  });

  it("accepts real CategoryController.CategoryResponse (without tenantId) and VoucherStore.CompensateResult", async () => {
    const realCategory = {
      categoryId: "eee731c4-644b-45d1-9f07-ff7abf4d01aa",
      categoryName: "Gia vị",
      status: "ACTIVE",
      createdAt: "2026-12-14T16:56:37.168851Z",
      updatedAt: "2026-12-14T16:56:37.168851Z",
    };
    globalThis.fetch = (async () =>
      new Response(JSON.stringify([realCategory]), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      })) as typeof fetch;
    const listed = await listCategories();
    expect(listed).toHaveLength(1);
    expect(listed[0].categoryName).toBe("Gia vị");

    globalThis.fetch = (async () =>
      new Response(JSON.stringify(realCategory), {
        status: 201,
        headers: { "Content-Type": "application/json" },
      })) as typeof fetch;
    const created = await createCategory("Gia vị", "k-cat-real");
    expect(created.categoryId).toBe(realCategory.categoryId);

    const realCompensate = {
      compensationTransactionId: "428a92cc-c19b-46bd-a7d5-4b302c4457d1",
      originalTransactionId: "ed3e1549-141b-451b-bccb-5defa292dd6a",
      productId: "538ed73c-d21d-4ab7-88e2-4ab30a3d0013",
      movementType: "STOCK_IN",
      deltaQuantity: 2,
      beforeOnHand: 4,
      afterOnHand: 6,
      beforeReserved: 0,
      afterReserved: 0,
      afterAvailable: 6,
      unitCode: "chai",
      reasonCode: "CORRECTION",
      reasonDetail: "Nhập lại do kiểm nhầm",
      createdAt: "2026-12-14T16:59:06.901Z",
      replayed: false,
    };
    globalThis.fetch = (async () =>
      new Response(JSON.stringify(realCompensate), {
        status: 201,
        headers: { "Content-Type": "application/json" },
      })) as typeof fetch;
    const comp = await compensateTransaction(
      realCompensate.originalTransactionId,
      { quantity: 2, reasonCode: "CORRECTION", reasonDetail: "Nhập lại do kiểm nhầm" },
      "k-comp-real",
    );
    expect(comp.afterOnHand).toBe(6);
    expect(comp.afterAvailable).toBe(6);
  });

  it("D7-01: accepts valid legacy products (all 3 initialStock* fields null) and rejects contradictory intent combinations", async () => {
    const legacyProduct = {
      productId: "p-leg-1",
      tenantId: "t1",
      categoryId: null,
      categoryName: null,
      sku: "SP000001",
      barcode: null,
      productName: "Sản phẩm cũ",
      unitCode: "cai",
      quantityScale: 0,
      sellingPrice: 10000,
      currency: "VND",
      status: "ACTIVE",
      version: 0,
      priceUpdatedAt: "2026-12-10T00:00:00Z",
      modifiedBy: "u1",
      createdAt: "2026-12-10T00:00:00Z",
      updatedAt: "2026-12-10T00:00:00Z",
      initialStockIntentType: null,
      initialStockStatus: null,
      initialQuantity: null,
      inventoryVoucherId: null,
      initialStockLastError: null,
    };
    const newProduct = {
      ...legacyProduct,
      productId: "p-new-1",
      sku: "SP000002",
      productName: "Sản phẩm mới",
      initialStockIntentType: "POSITIVE_INITIAL_STOCK",
      initialStockStatus: "SUCCEEDED",
      initialQuantity: 5,
      inventoryVoucherId: "v-1",
    };

    // Mixed page of legacy + new passes cleanly
    globalThis.fetch = (async () =>
      new Response(
        JSON.stringify({ items: [legacyProduct, newProduct], page: 0, size: 20, totalElements: 2, totalPages: 1 }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      )) as typeof fetch;
    const mixed = await searchProducts({});
    expect(mixed.items).toHaveLength(2);
    expect(mixed.items[0].initialStockStatus).toBeNull();

    // Contradictory combinations must be rejected
    await expectInvalidSchema(
      () => searchProducts({}),
      {
        items: [{ ...legacyProduct, initialStockIntentType: "POSITIVE_INITIAL_STOCK" }],
        page: 0,
        size: 20,
        totalElements: 1,
        totalPages: 1,
      },
    );
    await expectInvalidSchema(
      () => searchProducts({}),
      {
        items: [{ ...legacyProduct, inventoryVoucherId: "v-orphan" }],
        page: 0,
        size: 20,
        totalElements: 1,
        totalPages: 1,
      },
    );
  });

  it("D7-03: enforces strict balance invariants (S>=R>=0, A=S-R decimal-safe, scale matching unit, no missing S/R/A when initialized)", async () => {
    const validKg = {
      productId: "p-kg",
      sku: "SP000010",
      barcode: null,
      productName: "Gạo ST25",
      unitCode: "kg",
      quantityScale: 3,
      productStatus: "ACTIVE",
      balanceInitialized: true,
      onHandQuantity: 0.3,
      reservedQuantity: 0.1,
      availableQuantity: 0.2,
      minimumQuantity: 0,
      stockStatus: "NORMAL",
      isUnderThreshold: false,
      balanceVersion: 1,
      updatedAt: "2026-12-14T10:00:00Z",
      activeCountLocked: false,
    };
    const validZero = {
      ...validKg,
      productId: "p-eq",
      unitCode: "chai",
      quantityScale: 0,
      onHandQuantity: 3,
      reservedQuantity: 3,
      availableQuantity: 0,
      minimumQuantity: null,
      stockStatus: "ALL_RESERVED",
    };
    const validUninitialized = {
      ...validKg,
      productId: "p-uninit",
      unitCode: "chai",
      quantityScale: 0,
      balanceInitialized: false,
      onHandQuantity: null,
      reservedQuantity: null,
      availableQuantity: null,
      minimumQuantity: null,
      stockStatus: null,
    };

    globalThis.fetch = (async () =>
      new Response(
        JSON.stringify({
          items: [validKg, validZero, validUninitialized],
          page: 0,
          size: 20,
          totalElements: 3,
          totalPages: 1,
          fetchedAt: "2026-12-14T10:00:00Z",
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      )) as typeof fetch;
    const ok = await listBalances({});
    expect(ok.items).toHaveLength(3);

    // Invalid: initialized missing S / R / A / stockStatus / undefined
    await expectInvalidSchema(() => getBalanceDetail("p-kg"), { ...validKg, onHandQuantity: undefined });
    await expectInvalidSchema(() => getBalanceDetail("p-kg"), { ...validKg, reservedQuantity: undefined });
    await expectInvalidSchema(() => getBalanceDetail("p-kg"), { ...validKg, availableQuantity: undefined });
    await expectInvalidSchema(() => getBalanceDetail("p-kg"), { ...validKg, onHandQuantity: null });
    await expectInvalidSchema(() => getBalanceDetail("p-kg"), { ...validKg, stockStatus: null });
    await expectInvalidSchema(() => getBalanceDetail("p-kg"), { ...validKg, minimumQuantity: undefined });
    // Invalid math/scale: S < R, A != S - R, negative, bad decimal scale, unit/scale mismatch
    await expectInvalidSchema(() => getBalanceDetail("p-kg"), {
      ...validKg,
      onHandQuantity: 2,
      reservedQuantity: 3,
      availableQuantity: -1,
    });
    await expectInvalidSchema(() => getBalanceDetail("p-kg"), {
      ...validKg,
      onHandQuantity: 1,
      reservedQuantity: 0.2,
      availableQuantity: 0.9,
    });
    await expectInvalidSchema(() => getBalanceDetail("p-kg"), {
      ...validZero,
      onHandQuantity: 1.5,
      reservedQuantity: 0,
      availableQuantity: 1.5,
    });
    await expectInvalidSchema(() => getBalanceDetail("p-kg"), {
      ...validKg,
      unitCode: "cai",
      quantityScale: 3,
    });
    // Uninitialized must NOT have fabricated non-null S/R/A/stockStatus
    await expectInvalidSchema(() => getBalanceDetail("p-uninit"), {
      ...validUninitialized,
      availableQuantity: 0,
    });
  });

  it("D7-04 & D7-06: supports service ledger transactions (actorUserId=null + sourceService) and enforces per-operation lookup evidence", async () => {
    globalThis.fetch = (async () =>
      new Response(
        JSON.stringify({
          items: [
            {
              transactionId: "tx-svc-1",
              productId: "p-1",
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
              referenceId: "ord-1",
              referenceType: "ORDER",
              actorUserId: null,
              sourceService: "order-service",
              createdAt: "2026-12-14T10:00:00Z",
            },
          ],
          page: 0,
          size: 20,
          totalElements: 1,
          totalPages: 1,
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      )) as typeof fetch;

    const ledger = await searchStockLedger({});
    expect(ledger.items[0].actorUserId).toBeNull();
    expect(ledger.items[0].sourceService).toBe("order-service");

    // D7-06: SUCCEEDED STOCK_IN missing voucherCode (resourceCode) or resourceId is rejected
    await expectInvalidSchema(() => lookupInventoryOperation("STOCK_IN", "k-in"), {
      operationType: "STOCK_IN",
      requestKey: "k-in",
      status: "SUCCEEDED",
      resourceId: "v-1",
      resourceCode: null,
      errorCode: null,
      rejectionClass: null,
      errorMessage: null,
      updatedAt: "2026-12-14T10:00:00Z",
    });

    // D7-06: SUCCEEDED UPDATE_THRESHOLD matching wrong productId is rejected
    await expectInvalidSchema(() => lookupInventoryOperation("UPDATE_THRESHOLD", "k-thr", "p-1"), {
      operationType: "UPDATE_THRESHOLD",
      requestKey: "k-thr",
      status: "SUCCEEDED",
      resourceId: "p-OTHER",
      resourceCode: null,
      errorCode: null,
      rejectionClass: null,
      errorMessage: null,
      updatedAt: "2026-12-14T10:00:00Z",
    });

    // D7-06: SUCCEEDED RETRY_INITIAL_STOCK without initialStockStatus === 'SUCCEEDED' is rejected
    await expectInvalidSchema(() => lookupProductOperation("RETRY_INITIAL_STOCK", "k-ret", "p-1"), {
      operationType: "RETRY_INITIAL_STOCK",
      requestKey: "k-ret",
      status: "SUCCEEDED",
      resourceId: "p-1",
      resourceCode: "SP1",
      initialStockStatus: "RETRY_REQUIRED",
      errorCode: null,
      rejectionClass: null,
      errorMessage: null,
      updatedAt: "2026-12-14T10:00:00Z",
    });

    // D7-06: NEEDS_RECONCILIATION is valid lookup status
    globalThis.fetch = (async () =>
      new Response(
        JSON.stringify({
          operationType: "STOCK_OUT",
          requestKey: "k-out",
          status: "NEEDS_RECONCILIATION",
          resourceId: null,
          resourceCode: null,
          errorCode: "AMBIGUOUS",
          rejectionClass: "TRANSIENT_OR_UNCERTAIN",
          errorMessage: "Cần đối chiếu.",
          updatedAt: "2026-12-14T10:00:00Z",
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      )) as typeof fetch;
    const rec = await lookupInventoryOperation("STOCK_OUT", "k-out");
    expect(rec.status).toBe("NEEDS_RECONCILIATION");
  });

  it("validates Phase 2 stock count & adjustment API wrappers strictly", async () => {
    await expectInvalidSchema(() => getActiveCountSession(), {});
    await expectInvalidSchema(() => openCountSession({ productId: "p-1" }, "k-open"), {
      sessionId: "s-1",
    });
    await expectInvalidSchema(() => extendCountSession("s-1", "extend-s-1-1"), {
      sessionId: "other-session",
      productId: "p-1",
      status: "OPEN",
      openedAt: "2026-12-15T10:00:00Z",
      expiresAt: "2026-12-15T10:25:00Z",
      extensionCount: 1,
      maxExtensions: 2,
      resumedExisting: false,
    });
    await expectInvalidSchema(() => cancelCountSession("s-1", null, "k-cancel"), {});
    await expectInvalidSchema(() => previewCountSession("s-1", 5), {
      cutoffSystemQuantity: 10,
      actualQuantity: -1,
      deltaQuantity: -11,
      reasonRequired: true,
    });
    await expectInvalidSchema(
      () => submitCountSession("s-1", { actualQuantity: 5 }, "k-sub"),
      { countId: "c-1" },
    );
    await expectInvalidSchema(() => listCountSessions(), { items: [] });
    await expectInvalidSchema(() => getCountSessionDetail("s-1"), { sessionId: "s-1" });
    await expectInvalidSchema(() => listAdjustments(), { items: [] });
    await expectInvalidSchema(() => getAdjustmentDetail("a-1"), { adjustmentId: "a-1" });
    await expectInvalidSchema(() => approveAdjustment("a-1", "k-app"), {
      adjustmentId: "a-1",
      countId: "c-1",
      productId: "p-1",
      status: "APPROVED",
      deltaQuantity: -2,
      transactionId: null,
      onHandBefore: 10,
      onHandAfter: 8,
      reservedAfter: 0,
      decisionReason: null,
      withdrawReason: null,
      decidedAt: "2026-12-15T10:00:00Z",
      withdrawnAt: null,
      replayed: false,
    });
    await expectInvalidSchema(() => rejectAdjustment("a-1", "Sai số", "k-rej"), {
      adjustmentId: "a-1",
      countId: "c-1",
      productId: "p-1",
      status: "REJECTED",
      deltaQuantity: -2,
      transactionId: null,
      onHandBefore: null,
      onHandAfter: null,
      reservedAfter: null,
      decisionReason: "",
      withdrawReason: null,
      decidedAt: "2026-12-15T10:00:00Z",
      withdrawnAt: null,
      replayed: false,
    });
    await expectInvalidSchema(() => withdrawAdjustment("a-1", "Kiểm lại", "k-wd"), {
      adjustmentId: "a-1",
      countId: "c-1",
      productId: "p-1",
      status: "REJECTED",
      deltaQuantity: -2,
      transactionId: null,
      onHandBefore: null,
      onHandAfter: null,
      reservedAfter: null,
      decisionReason: "Sai command",
      withdrawReason: null,
      decidedAt: "2026-12-15T10:00:00Z",
      withdrawnAt: null,
      replayed: false,
    });

    // D11-04: extendCountSession enforces exact step & 35m max window
    await expectInvalidSchema(() => extendCountSession("s-1", "extend-s-1-2", 2), {
      sessionId: "s-1",
      productId: "p-1",
      status: "OPEN",
      openedAt: "2026-12-15T10:00:00Z",
      expiresAt: "2026-12-15T10:25:00Z",
      extensionCount: 1,
      maxExtensions: 2,
      recountOfAdjustmentId: null,
      recountOfCountId: null,
      sourceIncidentId: null,
      resumedExisting: false,
    });
    await expectInvalidSchema(() => extendCountSession("s-1", "extend-s-1-2", 2), {
      sessionId: "s-1",
      productId: "p-1",
      status: "OPEN",
      openedAt: "2026-12-15T10:00:00Z",
      expiresAt: "2026-12-15T10:36:00Z",
      extensionCount: 2,
      maxExtensions: 2,
      recountOfAdjustmentId: null,
      recountOfCountId: null,
      sourceIncidentId: null,
      resumedExisting: false,
    });

    // D11-04: submitCountSession validates productId, actualQuantity, reasonCode, and allowed approvalBlockedReason
    await expectInvalidSchema(
      () => submitCountSession("s-1", { actualQuantity: 8, reasonCode: "DAMAGED" }, "k-sub", { expectedProductId: "p-1" }),
      {
        countId: "c-1",
        sessionId: "s-1",
        productId: "p-other",
        sessionStatus: "COMPLETED",
        systemQuantity: 10,
        actualQuantity: 8,
        deltaQuantity: -2,
        reasonCode: "DAMAGED",
        note: null,
        adjustmentId: "a-1",
        adjustmentStatus: "PENDING",
        approvalBlockedReason: null,
        recountOfCountId: null,
        recountOfAdjustmentId: null,
        sourceIncidentId: null,
        countedAt: "2026-12-15T10:05:00Z",
        newlySubmitted: true,
      },
    );
    await expectInvalidSchema(
      () => submitCountSession("s-1", { actualQuantity: 8, reasonCode: "DAMAGED" }, "k-sub-arb", { expectedProductId: "p-1" }),
      {
        countId: "c-1",
        sessionId: "s-1",
        productId: "p-1",
        sessionStatus: "COMPLETED",
        systemQuantity: 10,
        actualQuantity: 8,
        deltaQuantity: -2,
        reasonCode: "DAMAGED",
        note: null,
        adjustmentId: null,
        adjustmentStatus: null,
        approvalBlockedReason: "arbitrary",
        recountOfCountId: null,
        recountOfAdjustmentId: null,
        sourceIncidentId: null,
        countedAt: "2026-12-15T10:05:00Z",
        newlySubmitted: true,
      },
    );
  });
});
