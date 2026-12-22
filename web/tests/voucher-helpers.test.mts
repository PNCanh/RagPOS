import assert from "node:assert/strict";
import { describe, it } from "node:test";
import {
  voucherLineMessage,
  applyScannedProductToLines,
  canShowCompensateAction,
  computeProjectedVoucherLine,
  mergeProductIntoDraftLines,
  parseAlertSummary,
  validateCompensationForm,
  validateVoucherDraft,
} from "../features/inventory/voucher-helpers.ts";
import type { InventoryBalanceView } from "../types/product-inventory.ts";

function sampleBalance(overrides: Partial<InventoryBalanceView> = {}): InventoryBalanceView {
  return {
    productId: "p-1",
    sku: "SP000001",
    barcode: "001122",
    productName: "Nước suối",
    unitCode: "chai",
    quantityScale: 0,
    productStatus: "ACTIVE",
    balanceInitialized: true,
    onHandQuantity: 20,
    reservedQuantity: 4,
    availableQuantity: 16,
    minimumQuantity: 5,
    stockStatus: "NORMAL",
    isUnderThreshold: false,
    balanceVersion: 1,
    updatedAt: "2026-12-14T10:00:00Z",
    activeCountLocked: false,
    ...overrides,
  };
}

describe("inventory voucher & compensation helpers (K14, D5-05, D5-08, D5-12, D5-13)", () => {
  it("K14 / D5-05: barcode increments integer units (+1) and adds kg/lit with EMPTY quantity waiting for manual input", () => {
    const chai = sampleBalance({ productId: "p-chai", unitCode: "chai", quantityScale: 0 });
    const kg = sampleBalance({ productId: "p-kg", sku: "SP000002", productName: "Gạo", unitCode: "kg", quantityScale: 3 });

    const r1 = applyScannedProductToLines([], chai);
    assert.equal(r1.action, "added_integer");
    assert.equal(r1.lines[0].quantityText, "1");

    const r2 = applyScannedProductToLines(r1.lines, chai);
    assert.equal(r2.action, "incremented");
    assert.equal(r2.lines[0].quantityText, "2");

    // First scan of kg adds row with EMPTY quantityText, NEVER auto-1!
    const rKg1 = applyScannedProductToLines(r2.lines, kg);
    assert.equal(rKg1.action, "focused_decimal");
    assert.equal(rKg1.focusProductId, "p-kg");
    assert.equal(rKg1.lines[1].quantityText, "");

    // User types weight 1.25; repeat scan of kg MUST preserve typed value and NOT +1!
    const withTypedWeight = rKg1.lines.map((l) =>
      l.product.productId === "p-kg" ? { ...l, quantityText: "1.25" } : l,
    );
    const rKg2 = applyScannedProductToLines(withTypedWeight, kg);
    assert.equal(rKg2.action, "focused_decimal");
    assert.equal(rKg2.focusProductId, "p-kg");
    assert.equal(rKg2.lines[1].quantityText, "1.25");

    // Empty kg line is blocked on submit
    const emptyValidation = validateVoucherDraft({
      mode: "stock-in",
      reasonCode: "NEW_PURCHASE",
      reasonDetail: "",
      lines: rKg1.lines,
    });
    assert.ok(emptyValidation.lineErrors["p-kg"]);

    // Locked product rejected cleanly
    const locked = sampleBalance({ productId: "p-lock", sku: "SP99", activeCountLocked: true });
    const resLock = mergeProductIntoDraftLines(r2.lines, locked, 1);
    assert.ok(resLock.error);
  });

  it("D5-13: stock-out rejects uninitialized balance explicitly instead of treating null availableQuantity as 0", () => {
    const uninitialized = sampleBalance({
      productId: "p-uninit",
      balanceInitialized: false,
      onHandQuantity: null,
      reservedQuantity: null,
      availableQuantity: null,
      stockStatus: null,
    });
    const res = validateVoucherDraft({
      mode: "stock-out",
      reasonCode: "DAMAGED",
      reasonDetail: "Hư",
      lines: [{ product: uninitialized, quantityText: "1" }],
    });
    assert.ok(res.lineErrors["p-uninit"]);
    assert.ok(res.lineErrors["p-uninit"]?.includes("chưa khởi tạo"));

    const avail5 = sampleBalance({ onHandQuantity: 20, reservedQuantity: 15, availableQuantity: 5 });
    const exceedErr = validateVoucherDraft({
      mode: "stock-out",
      reasonCode: "DAMAGED",
      reasonDetail: "Vỡ",
      lines: [{ product: avail5, quantityText: "6" }],
    });
    assert.ok(exceedErr.lineErrors["p-1"]);
  });

  it("D5-07 / D5-08: projects voucher after-onHand/afterAvailable and gates compensation using ledger metadata", () => {
    const line = sampleBalance({ quantityScale: 3, onHandQuantity: 10.5, reservedQuantity: 2.5, availableQuantity: 8 });
    const projIn = computeProjectedVoucherLine("stock-in", line, 1.25);
    assert.equal(projIn.projectedOnHand, 11.75);
    assert.equal(projIn.projectedAvailable, 9.25);

    const projOut = computeProjectedVoucherLine("stock-out", line, 1.25);
    assert.equal(projOut.projectedOnHand, 9.25);
    assert.equal(projOut.projectedAvailable, 6.75);

    assert.equal(
      canShowCompensateAction(
        {
          movementType: "STOCK_IN",
          isInitialStock: false,
          compensatesTransactionId: null,
          compensatedByTransactionId: null,
          canCompensate: true,
        },
        true,
      ),
      true,
    );
    assert.equal(
      canShowCompensateAction(
        {
          movementType: "STOCK_IN",
          isInitialStock: true,
          compensatesTransactionId: null,
          compensatedByTransactionId: null,
          canCompensate: false,
        },
        true,
      ),
      false,
    );
    assert.equal(
      canShowCompensateAction(
        {
          movementType: "STOCK_IN",
          isInitialStock: false,
          compensatesTransactionId: null,
          compensatedByTransactionId: "tx-comp",
          canCompensate: false,
        },
        true,
      ),
      false,
    );
    assert.equal(
      canShowCompensateAction(
        {
          movementType: "STOCK_IN",
          isInitialStock: false,
          compensatesTransactionId: null,
          compensatedByTransactionId: null,
          canCompensate: true,
        },
        false,
      ),
      false,
    );
  });

  it("D5-08 / D5-12: validates integer/decimal compensation scale and parses alert JSON into readable Vietnamese summary", () => {
    // Even if deltaQuantity is whole number 5, scale=3 allows decimal compensation 1.25
    const decOk = validateCompensationForm({
      quantityText: "1.25",
      maxQuantity: 5,
      quantityScale: 3,
      reasonCode: "CORRECTION",
      reasonDetail: "Cân lại thực tế",
    });
    assert.equal(decOk.error, undefined);
    assert.equal(decOk.quantity, 1.25);

    const intReject = validateCompensationForm({
      quantityText: "1.25",
      maxQuantity: 5,
      quantityScale: 0,
      reasonCode: "CORRECTION",
      reasonDetail: "Nhập sai",
    });
    assert.ok(intReject.error);

    const summary = parseAlertSummary(
      JSON.stringify({ voucherCode: "PK-OUT-000012", totalLines: 2, reasonCode: "DAMAGED", reasonDetail: "Vỡ chai" }),
    );
    assert.equal(summary.voucherCode, "PK-OUT-000012");
    assert.ok(summary.humanText.includes("PK-OUT-000012"));
    assert.equal(summary.humanText.includes("{"), false);
  });
});

it("INV-10 shows the rejected quantity and never projects a negative balance", () => {
  const product = sampleBalance({ sku: "SP000021", onHandQuantity: 10, reservedQuantity: 3, availableQuantity: 7 });
  const error = { productId: product.productId, lineIndex: 0, code: "INSUFFICIENT_AVAILABLE_STOCK",
    availableQuantity: 7, message: "Thiếu hàng" };
  assert.equal(voucherLineMessage(error, { product, quantityText: "8" }),
    "SP000021 chỉ còn khả dụng 7, bạn đang yêu cầu xuất 8.");
  assert.equal(computeProjectedVoucherLine("stock-out", product, 8).projectedAvailable, null);
  assert.equal(computeProjectedVoucherLine("stock-out", product, 7).projectedAvailable, 0);
  assert.equal(voucherLineMessage({ ...error, code: "PRODUCT_COUNT_IN_PROGRESS", message: "Đang kiểm kê" },
    { product, quantityText: "8" }), "Đang kiểm kê");
});

it("localizes labels while keeping submitted codes", async () => {
  const { reasonLabel, STOCK_IN_REASONS } = await import("../features/inventory/voucher-helpers.ts");
  const { unitLabel } = await import("../features/products/validation.ts");
  assert.equal(reasonLabel("REPLENISHMENT"), "Bổ sung hàng");
  assert.equal(reasonLabel("INTERNAL_USE"), "Sử dụng nội bộ");
  assert.equal(reasonLabel("INITIAL_STOCK"), "Tồn ban đầu");
  assert.equal(unitLabel("hop"), "Hộp");
  assert.equal(unitLabel("unknown"), "Đơn vị khác");
  assert.equal(STOCK_IN_REASONS.find(r => r.label === "Bổ sung hàng")?.code, "REPLENISHMENT");
});
