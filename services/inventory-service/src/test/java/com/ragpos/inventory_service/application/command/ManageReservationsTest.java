package com.ragpos.inventory_service.application.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.ragpos.inventory_service.application.command.ManageReservations.ReserveRequest;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationLine;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.math.BigDecimal;
import java.time.Clock;

class ManageReservationsTest {
	private final UUID tenant = UUID.randomUUID();
	private final UUID order = UUID.randomUUID();
	private final ReservationStore store = mock(ReservationStore.class);
	private final ManageReservations manage = new ManageReservations(mock(ReservationStore.OrderAccess.class),
			new ReserveOrderStock(store, null, Clock.systemUTC()), null, null);

	private static ReservationLine line(UUID item, UUID product, String qty) {
		return new ReservationLine(item, product, new BigDecimal(qty), "chai", 3, BigDecimal.TEN, 1L);
	}

	@Test
	void reserveRequiresIdempotencyKeyAndValidLines() {
		ReserveRequest ok = new ReserveRequest(order, List.of(line(UUID.randomUUID(), UUID.randomUUID(), "1")));
		assertEquals("MISSING_IDEMPOTENCY_KEY",
				assertThrows(InventoryException.class, () -> manage.reserve(tenant, null, "order-service", " ", ok)).code());
		assertEquals("INVALID_IDEMPOTENCY_KEY",
				assertThrows(InventoryException.class, () -> manage.reserve(tenant, null, "order-service", "k".repeat(129), ok)).code());
		assertEquals("ITEMS_REQUIRED",
				assertThrows(InventoryException.class, () -> manage.reserve(tenant, null, "order-service", UUID.randomUUID().toString(), new ReserveRequest(order, List.of()))).code());
		assertEquals("INVALID_QUANTITY",
				assertThrows(InventoryException.class, () -> manage.reserve(tenant, null, "order-service", UUID.randomUUID().toString(),
						new ReserveRequest(order, List.of(line(UUID.randomUUID(), UUID.randomUUID(), "0"))))).code());
		assertEquals("INVALID_QUANTITY_SCALE",
				assertThrows(InventoryException.class, () -> manage.reserve(tenant, null, "order-service", UUID.randomUUID().toString(),
						new ReserveRequest(order, List.of(line(UUID.randomUUID(), UUID.randomUUID(), "1.0001"))))).code());
		UUID product = UUID.randomUUID();
		assertEquals("DUPLICATE_ORDER_PRODUCT",
				assertThrows(InventoryException.class, () -> manage.reserve(tenant, null, "order-service", UUID.randomUUID().toString(),
						new ReserveRequest(order, List.of(line(UUID.randomUUID(), product, "1"), line(UUID.randomUUID(), product, "2"))))).code());
		verifyNoInteractions(store);
	}

	@Test
	void legacyPayloadCannotSkipPriceVerification() {
		var line = new ReservationLine(UUID.randomUUID(), UUID.randomUUID(), BigDecimal.ONE, null, null, null, null);
		assertEquals("PRICE_EVIDENCE_REQUIRED", assertThrows(InventoryException.class, () -> manage.reserve(tenant, null,
				"order-service", UUID.randomUUID().toString(), new ReserveRequest(order, List.of(line)))).code());
	}

	@Test
	void legacyCancelAndCommitNeedEvidence() {
		UUID id = UUID.randomUUID();
		assertEquals("PAYMENT_NOT_CLOSED", assertThrows(InventoryException.class, () -> manage.release(tenant, null,
				"order-service", id, new ManageReservations.ReleaseRequest("cancel", null, null, null, null))).code());
		assertEquals("PAYMENT_PROOF_REQUIRED", assertThrows(InventoryException.class, () -> manage.commit(tenant, null,
				"order-service", id, new ManageReservations.CommitRequest(order, null, null, null, null))).code());
	}

	@Test
	void guaranteeRequiresOrderAndOperation() {
		assertThrows(InventoryException.class, () -> manage.guarantee(tenant, null, "order-service", order, null, order));
		assertThrows(InventoryException.class, () -> manage.guarantee(tenant, null, "payment-service", order, order, null));
	}

	@Test
	void rejectUnknownCallerRatherThanTruncatingSource() {
		assertThrows(InventoryException.class, () -> manage.reserve(tenant, null, "x".repeat(80), "k", null));
	}

	@Test
	void paymentMayNotIssue() {
		assertEquals("INTERNAL_SERVICE_FORBIDDEN", assertThrows(InventoryException.class,
				() -> manage.commit(tenant, null, "payment-service", order, null)).code());
	}
}
