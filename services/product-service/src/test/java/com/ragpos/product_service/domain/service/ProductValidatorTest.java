package com.ragpos.product_service.domain.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.RejectionClass;
import com.ragpos.product_service.domain.model.UnitDefinition;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ProductValidatorTest {

	@Test
	void supportsExactlyTenFixedUnitsWithExpectedScales() {
		assertEquals(10, UnitDefinition.values().length);
		for (String integerUnit : new String[]{"cai", "chai", "lon", "hop", "goi", "tui", "thung", "bo"}) {
			UnitDefinition def = UnitDefinition.fromCode(integerUnit);
			assertEquals(integerUnit, def.code());
			assertEquals(0, def.quantityScale());
		}
		assertEquals(3, UnitDefinition.fromCode("kg").quantityScale());
		assertEquals(3, UnitDefinition.fromCode("lit").quantityScale());
		assertEquals(UnitDefinition.CHAI, UnitDefinition.fromCode(" CHAI "));

		ProductException ex = assertThrows(ProductException.class, () -> UnitDefinition.fromCode("piece"));
		assertEquals(HttpStatus.BAD_REQUEST, ex.status());
		assertEquals("INVALID_UNIT", ex.code());
		assertEquals(RejectionClass.DEFINITIVE_BUSINESS_REJECTION, ex.rejectionClass());
		assertThrows(ProductException.class, () -> UnitDefinition.fromCode(null));
		assertThrows(ProductException.class, () -> UnitDefinition.fromCode("   "));
	}

	@Test
	void validatesSellingPriceAsPositiveIntegerVndWithinNumeric18Scale2() {
		assertEquals(new BigDecimal("12500"), ProductValidator.validateSellingPriceVnd(new BigDecimal("12500")));
		assertEquals(new BigDecimal("12500"), ProductValidator.validateSellingPriceVnd(new BigDecimal("12500.00")));
		assertEquals(new BigDecimal("1"), ProductValidator.validateSellingPriceVnd(BigDecimal.ONE));
		assertEquals(
				new BigDecimal("9999999999999999"),
				ProductValidator.validateSellingPriceVnd(new BigDecimal("9999999999999999")));

		assertThrows(ProductException.class, () -> ProductValidator.validateSellingPriceVnd(null));
		assertThrows(ProductException.class, () -> ProductValidator.validateSellingPriceVnd(BigDecimal.ZERO));
		assertThrows(ProductException.class, () -> ProductValidator.validateSellingPriceVnd(new BigDecimal("-100")));
		assertThrows(ProductException.class, () -> ProductValidator.validateSellingPriceVnd(new BigDecimal("12.5")));
		assertThrows(ProductException.class, () -> ProductValidator.validateSellingPriceVnd(new BigDecimal("10000000000000000")));
	}

	@Test
	void normalizesSkuAndBarcodeAndPreservesLeadingZeros() {
		assertTrue(ProductValidator.normalizeOptionalSku(null).isEmpty());
		assertTrue(ProductValidator.normalizeOptionalSku("   ").isEmpty());
		assertEquals("SP000001", ProductValidator.normalizeOptionalSku(" sp000001 ").orElseThrow());
		assertEquals("A".repeat(60), ProductValidator.normalizeOptionalSku("a".repeat(60)).orElseThrow());
		assertThrows(ProductException.class, () -> ProductValidator.normalizeOptionalSku("A".repeat(61)));

		assertTrue(ProductValidator.normalizeOptionalBarcode(null).isEmpty());
		assertTrue(ProductValidator.normalizeOptionalBarcode("   ").isEmpty());
		assertEquals("0012", ProductValidator.normalizeOptionalBarcode(" 0012 ").orElseThrow());
		assertEquals("00AB12", ProductValidator.normalizeOptionalBarcode(" 00AB12 ").orElseThrow());
		assertEquals("9".repeat(80), ProductValidator.normalizeOptionalBarcode("9".repeat(80)).orElseThrow());
		assertThrows(ProductException.class, () -> ProductValidator.normalizeOptionalBarcode("9".repeat(81)));
		assertThrows(ProductException.class, () -> ProductValidator.normalizeOptionalBarcode("0012-ABC"));
		assertThrows(ProductException.class, () -> ProductValidator.normalizeOptionalBarcode("0012 34"));
	}

	@Test
	void validatesProductNameAndCategoryNameBoundaries() {
		assertEquals("Nước suối", ProductValidator.normalizeProductName("  Nước suối  "));
		assertEquals("A".repeat(200), ProductValidator.normalizeProductName("A".repeat(200)));
		assertThrows(ProductException.class, () -> ProductValidator.normalizeProductName(null));
		assertThrows(ProductException.class, () -> ProductValidator.normalizeProductName("   "));
		assertThrows(ProductException.class, () -> ProductValidator.normalizeProductName("A".repeat(201)));

		assertEquals("Đồ uống", ProductValidator.normalizeCategoryName("  Đồ uống  "));
		assertEquals("B".repeat(150), ProductValidator.normalizeCategoryName("B".repeat(150)));
		assertThrows(ProductException.class, () -> ProductValidator.normalizeCategoryName(null));
		assertThrows(ProductException.class, () -> ProductValidator.normalizeCategoryName("   "));
		assertThrows(ProductException.class, () -> ProductValidator.normalizeCategoryName("B".repeat(151)));
	}

	@Test
	void validatesQuantityScaleAndInitialStockWithoutSilentRounding() {
		assertEquals(new BigDecimal("5"), ProductValidator.validateQuantityForUnit(new BigDecimal("5"), UnitDefinition.CHAI));
		assertEquals(new BigDecimal("5"), ProductValidator.validateQuantityForUnit(new BigDecimal("5.000"), UnitDefinition.CHAI));
		assertThrows(ProductException.class,
				() -> ProductValidator.validateQuantityForUnit(new BigDecimal("1.25"), UnitDefinition.CHAI));
		assertThrows(ProductException.class,
				() -> ProductValidator.validateQuantityForUnit(new BigDecimal("-1"), UnitDefinition.CHAI));

		assertEquals(new BigDecimal("1.25"), ProductValidator.validateQuantityForUnit(new BigDecimal("1.25"), UnitDefinition.KG));
		assertEquals(new BigDecimal("0.125"), ProductValidator.validateQuantityForUnit(new BigDecimal("0.125"), UnitDefinition.LIT));
		assertThrows(ProductException.class,
				() -> ProductValidator.validateQuantityForUnit(new BigDecimal("1.2345"), UnitDefinition.KG));
		assertThrows(ProductException.class,
				() -> ProductValidator.validateQuantityForUnit(new BigDecimal("1000000000000000"), UnitDefinition.KG));

		assertEquals(BigDecimal.ZERO, ProductValidator.validateInitialStockQuantity(null, UnitDefinition.CHAI));
		assertEquals(BigDecimal.ZERO, ProductValidator.validateInitialStockQuantity(BigDecimal.ZERO, UnitDefinition.KG));
		assertEquals(new BigDecimal("2.5"), ProductValidator.validateInitialStockQuantity(new BigDecimal("2.5"), UnitDefinition.KG));
		assertThrows(ProductException.class,
				() -> ProductValidator.validateInitialStockQuantity(new BigDecimal("-0.5"), UnitDefinition.KG));
	}

	@Test
	void roundsLineAmountHalfUpOncePerLineForWeightedUnits() {
		assertEquals(
				new BigDecimal("1563"),
				ProductValidator.calculateLineAmountVnd(new BigDecimal("0.125"), new BigDecimal("12500"), UnitDefinition.KG));
		assertEquals(
				new BigDecimal("0"),
				ProductValidator.calculateLineAmountVnd(new BigDecimal("0.001"), new BigDecimal("499"), UnitDefinition.LIT));
		assertEquals(
				new BigDecimal("25000"),
				ProductValidator.calculateLineAmountVnd(new BigDecimal("2"), new BigDecimal("12500"), UnitDefinition.CHAI));
	}
}
