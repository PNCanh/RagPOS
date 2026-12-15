package com.ragpos.inventory_service.domain.service;

import com.ragpos.inventory_service.domain.model.AdjustmentStatus;
import com.ragpos.inventory_service.domain.model.CountSessionStatus;
import com.ragpos.inventory_service.domain.model.DiscrepancyReason;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StockCountPolicyTest {

	@Test
	void computesInitial15mExtensionPlus10mMax2Cap35mAndEnforcesExpiryBoundary() {
		Instant opened = Instant.parse("2026-12-13T09:00:00Z");
		assertEquals(Instant.parse("2026-12-13T09:15:00Z"), StockCountPolicy.initialExpiresAt(opened));

		// Extend #1 at 09:14 -> 09:25
		assertEquals(
				Instant.parse("2026-12-13T09:25:00Z"),
				StockCountPolicy.nextExpiresAt(opened, opened.plusSeconds(900), 0, opened.plusSeconds(840)));

		// Extend #2 at 09:24:59 -> 09:35
		assertEquals(
				Instant.parse("2026-12-13T09:35:00Z"),
				StockCountPolicy.nextExpiresAt(opened, opened.plusSeconds(1500), 1, opened.plusSeconds(1499)));

		// Extend #3 -> MAX_EXTENSIONS_REACHED
		InventoryException exMax = assertThrows(
				InventoryException.class,
				() -> StockCountPolicy.nextExpiresAt(opened, opened.plusSeconds(2100), 2, opened.plusSeconds(2000)));
		assertEquals("MAX_EXTENSIONS_REACHED", exMax.code());

		// Exactly at expiresAt -> expired
		assertTrue(StockCountPolicy.isExpiredAt(opened.plusSeconds(900), opened.plusSeconds(900)));
		assertFalse(StockCountPolicy.isExpiredAt(opened.plusSeconds(900), opened.plusSeconds(899)));
		InventoryException exExpired = assertThrows(
				InventoryException.class,
				() -> StockCountPolicy.nextExpiresAt(opened, opened.plusSeconds(900), 0, opened.plusSeconds(900)));
		assertEquals("SESSION_EXPIRED", exExpired.code());

		// Invalid temporal bounds
		assertThrows(
				InventoryException.class,
				() -> StockCountPolicy.nextExpiresAt(opened, opened.minusSeconds(1), 0, opened.plusSeconds(10)));
		assertThrows(
				InventoryException.class,
				() -> StockCountPolicy.nextExpiresAt(opened, opened.plusSeconds(2100), 1, opened.plusSeconds(100)));
	}

	@Test
	void enforcesStrictlyOverThreeDaysOverdueRuleAndDiscrepancyAndCancelReasons() {
		Instant createdAt = Instant.parse("2026-12-10T08:00:00Z");
		assertFalse(StockCountPolicy.isOverduePending(createdAt, createdAt.plus(Duration.ofDays(3))));
		assertTrue(StockCountPolicy.isOverduePending(createdAt, createdAt.plus(Duration.ofDays(3)).plusSeconds(1)));

		assertDoesNotThrow(() -> StockCountPolicy.validateDiscrepancyReason(BigDecimal.ZERO, null, null));
		assertDoesNotThrow(() -> StockCountPolicy.validateDiscrepancyReason(new BigDecimal("-5"), DiscrepancyReason.UNKNOWN, null));
		assertThrows(
				InventoryException.class,
				() -> StockCountPolicy.validateDiscrepancyReason(new BigDecimal("-5"), null, "Missing reason"));
		assertThrows(
				InventoryException.class,
				() -> StockCountPolicy.validateDiscrepancyReason(new BigDecimal("-5"), DiscrepancyReason.OTHER, "   "));

		// Owner cancelling another staff member's session MUST provide non-blank reason
		assertEquals("Cần nhập gấp", StockCountPolicy.validateCancelReason(true, false, " Cần nhập gấp "));
		InventoryException exOwnerNoReason = assertThrows(
				InventoryException.class,
				() -> StockCountPolicy.validateCancelReason(true, false, "   "));
		assertEquals("CANCEL_REASON_REQUIRED", exOwnerNoReason.code());
		// Self-cancel allows blank/optional reason
		assertNull(StockCountPolicy.validateCancelReason(false, true, "   "));
	}

	@Test
	void blocksInvalidTerminalTransitionsForSessionsAndAdjustments() {
		assertTrue(CountSessionStatus.OPEN.canTransitionTo(CountSessionStatus.COMPLETED));
		assertTrue(CountSessionStatus.OPEN.canTransitionTo(CountSessionStatus.CANCELLED));
		assertTrue(CountSessionStatus.OPEN.canTransitionTo(CountSessionStatus.EXPIRED));
		assertFalse(CountSessionStatus.CANCELLED.canTransitionTo(CountSessionStatus.OPEN));
		assertFalse(CountSessionStatus.EXPIRED.canTransitionTo(CountSessionStatus.OPEN));
		assertFalse(CountSessionStatus.COMPLETED.canTransitionTo(CountSessionStatus.EXPIRED));

		assertTrue(AdjustmentStatus.PENDING.canTransitionTo(AdjustmentStatus.APPROVED));
		assertTrue(AdjustmentStatus.PENDING.canTransitionTo(AdjustmentStatus.REJECTED));
		assertTrue(AdjustmentStatus.PENDING.canTransitionTo(AdjustmentStatus.WITHDRAWN));
		assertFalse(AdjustmentStatus.REJECTED.canTransitionTo(AdjustmentStatus.APPROVED));
		assertFalse(AdjustmentStatus.WITHDRAWN.canTransitionTo(AdjustmentStatus.APPROVED));
	}
}
