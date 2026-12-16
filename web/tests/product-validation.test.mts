import assert from "node:assert/strict";
import { describe, it } from "node:test";
import {
  buildProductExportRows,
  sanitizeSpreadsheetText,
  validateBarcode,
  validateCategoryName,
  validateManualSku,
  validateProductName,
  validateQuantityByScale,
  validateSellingPriceVnd,
} from "../features/products/validation.ts";

describe("product validation & export helpers (P01-P12, P16, D2-06)", () => {
  it("validates category and product names AFTER trim (D2-06)", () => {
    const padded150 = `  ${"a".repeat(150)}  `;
    assert.equal(validateCategoryName(padded150).value, "a".repeat(150));
    assert.ok(validateCategoryName(` ${"a".repeat(151)}`).error);
    assert.ok(validateCategoryName("   ").error);

    const prod200 = `  ${"b".repeat(200)}  `;
    assert.equal(validateProductName(prod200).value, "b".repeat(200));
    assert.ok(validateProductName("x".repeat(201)).error);
  });

  it("normalizes SKU, preserves leading-zero barcode text, and enforces scale & VND integer pricing", () => {
    assert.equal(validateManualSku(" sp-01 ").value, "SP-01");
    assert.equal(validateManualSku("").value, null);
    assert.ok(validateManualSku("bad sku!").error);

    assert.equal(validateBarcode(" 001234 ").value, "001234");
    assert.ok(validateBarcode("0012 34").error);

    assert.equal(validateSellingPriceVnd("15000").value, 15000);
    assert.ok(validateSellingPriceVnd("0").error);
    assert.ok(validateSellingPriceVnd("15000.5").error);

    assert.ok(validateQuantityByScale("1.5", 0).error);
    assert.equal(validateQuantityByScale("2", 0, { allowZero: true }).value, 2);
    assert.equal(validateQuantityByScale("1.25", 3).value, 1.25);
    assert.ok(validateQuantityByScale("1.2345", 3).error);
  });

  it("exports exact 8 Product columns with leading-zero text barcodes and formula neutralization", () => {
    assert.equal(sanitizeSpreadsheetText("=SUM(A1)"), "'=SUM(A1)");
    assert.equal(sanitizeSpreadsheetText("00123"), "00123");
    const rows = buildProductExportRows([
      {
        sku: "SP000001",
        barcode: "00123",
        productName: "+Đặc biệt",
        categoryName: "Đồ uống",
        unitCode: "chai",
        sellingPrice: 12000,
        currency: "VND",
        status: "ACTIVE",
      },
    ]);
    assert.equal(rows.length, 2);
    assert.equal(rows[0].length, 8);
    assert.equal(rows[1][1], "00123");
    assert.equal(rows[1][2], "'+Đặc biệt");
    assert.equal(rows[1][7], "Đang bán");
  });
});
