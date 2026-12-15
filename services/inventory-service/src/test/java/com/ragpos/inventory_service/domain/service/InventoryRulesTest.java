package com.ragpos.inventory_service.domain.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.StockInReason;
import com.ragpos.inventory_service.domain.model.StockOutReason;
import com.ragpos.inventory_service.domain.model.StockStatus;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class InventoryRulesTest {

	@Test
	void computesStockStatusAccordingToOrderedK15K17Rules() {
		assertEquals(StockStatus.OUT_OF_STOCK, InventoryRules.computeStatus(
				BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("5")));
		assertEquals(StockStatus.ALL_RESERVED, InventoryRules.computeStatus(
				new BigDecimal("5"), new BigDecimal("5"), new BigDecimal("10")));
		assertEquals(StockStatus.LOW_STOCK, InventoryRules.computeStatus(
				new BigDecimal("10"), new BigDecimal("4"), new BigDecimal("8")));
		// Equal minimum is NOT low stock; minimum=0 or NULL never alerts
		assertEquals(StockStatus.NORMAL, InventoryRules.computeStatus(
				new BigDecimal("10"), new BigDecimal("2"), new BigDecimal("8")));
		assertEquals(StockStatus.NORMAL, InventoryRules.computeStatus(
				new BigDecimal("10"), BigDecimal.ZERO, BigDecimal.ZERO));
		assertEquals(StockStatus.NORMAL, InventoryRules.computeStatus(
				new BigDecimal("10"), BigDecimal.ZERO, null));

		assertFalse(InventoryRules.isBelowThresholdForFilter(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));
		assertFalse(InventoryRules.isBelowThresholdForFilter(BigDecimal.ZERO, BigDecimal.ZERO, null));
		assertTrue(InventoryRules.isBelowThresholdForFilter(BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("3")));
	}

	@Test
	void enforcesQuantityScaleAndNumericLimitsWithoutSilentRounding() {
		assertEquals(new BigDecimal("5"), InventoryRules.validatePositiveQuantity(
				new BigDecimal("5.00"), 0, "quantity", "Số lượng"));

		InventoryException fractionalForUnit = assertThrows(InventoryException.class,
				() -> InventoryRules.validatePositiveQuantity(new BigDecimal("1.25"), 0, "quantity", "Số lượng"));
		assertEquals("INVALID_QUANTITY_SCALE", fractionalForUnit.code());

		assertEquals(new BigDecimal("1.250"), InventoryRules.validatePositiveQuantity(
				new BigDecimal("1.25"), 3, "quantity", "Số lượng"));

		InventoryException tooManyDecimals = assertThrows(InventoryException.class,
				() -> InventoryRules.validatePositiveQuantity(new BigDecimal("1.2345"), 3, "quantity", "Số lượng"));
		assertEquals("INVALID_QUANTITY_SCALE", tooManyDecimals.code());

		InventoryException negativeMin = assertThrows(InventoryException.class,
				() -> InventoryRules.validateOptionalNonNegativeMinimum(new BigDecimal("-1"), 0));
		assertEquals("INVALID_THRESHOLD", negativeMin.code());

		assertNull(InventoryRules.validateOptionalNonNegativeMinimum(null, 0));
		assertEquals(BigDecimal.ZERO, InventoryRules.validateOptionalNonNegativeMinimum(BigDecimal.ZERO, 0));
	}

	@Test
	void restrictsManualStockInFromSelectingInitialStockAndRequiresOtherDetail() {
		assertThrows(InventoryException.class, () -> StockInReason.parseForManualVoucher("INITIAL_STOCK"));
		assertEquals(StockInReason.NEW_PURCHASE, StockInReason.parseForManualVoucher("new_purchase"));

		assertTrue(StockOutReason.DAMAGED.triggersOwnerAlert());
		assertTrue(StockOutReason.LOSS.triggersOwnerAlert());
		assertFalse(StockOutReason.EXPIRED.triggersOwnerAlert());

		assertThrows(InventoryException.class,
				() -> InventoryRules.validateRequiredReasonDetailIfOther(true, "   ", "reasonDetail"));
	}
}
