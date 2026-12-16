package com.ragpos.inventory_service.application.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.command.ManageReservations.ReserveRequest;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient.Found;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient.NotFound;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient.Unreachable;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ExpiryCandidate;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationLine;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReserveCommand;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ManageReservationsTest {

	private final ReservationStore store = mock(ReservationStore.class);
	private final OrderPaymentStateClient orders = mock(OrderPaymentStateClient.class);
	private final ManageReservations manage = new ManageReservations(store, orders, 15);

	private final UUID tenant = UUID.randomUUID();
	private final UUID order = UUID.randomUUID();

	private static ReservationLine line(UUID item, UUID product, String qty) {
		return new ReservationLine(item, product, new BigDecimal(qty));
	}

	@Test
	void reserveRequiresIdempotencyKeyAndValidLines() {
		ReserveRequest ok = new ReserveRequest(order, List.of(line(UUID.randomUUID(), UUID.randomUUID(), "1")));
		assertEquals("MISSING_IDEMPOTENCY_KEY",
				assertThrows(DomainException.class, () -> manage.reserve(tenant, null, "order-service", " ", ok)).getErrorCode());
		assertEquals("INVALID_IDEMPOTENCY_KEY",
				assertThrows(DomainException.class, () -> manage.reserve(tenant, null, "x", "k".repeat(129), ok)).getErrorCode());
		assertEquals("VALIDATION_ERROR",
				assertThrows(DomainException.class, () -> manage.reserve(tenant, null, "x", "k", new ReserveRequest(order, List.of()))).getErrorCode());
		assertEquals("INVALID_QUANTITY",
				assertThrows(DomainException.class, () -> manage.reserve(tenant, null, "x", "k",
						new ReserveRequest(order, List.of(line(UUID.randomUUID(), UUID.randomUUID(), "0"))))).getErrorCode());
		assertEquals("INVALID_QUANTITY",
				assertThrows(DomainException.class, () -> manage.reserve(tenant, null, "x", "k",
						new ReserveRequest(order, List.of(line(UUID.randomUUID(), UUID.randomUUID(), "1.0001"))))).getErrorCode());
		UUID product = UUID.randomUUID();
		assertEquals("DUPLICATE_LINE",
				assertThrows(DomainException.class, () -> manage.reserve(tenant, null, "x", "k",
						new ReserveRequest(order, List.of(line(UUID.randomUUID(), product, "1"), line(UUID.randomUUID(), product, "2"))))).getErrorCode());
		verify(store, never()).reserve(any());
	}

	@Test
	void reservePassesHoldMinutesAndTruncatedSource() {
		manage.reserve(tenant, null, "s".repeat(80), " key-1 ",
				new ReserveRequest(order, List.of(line(UUID.randomUUID(), UUID.randomUUID(), "1.500"))));
		ArgumentCaptor<ReserveCommand> captor = ArgumentCaptor.forClass(ReserveCommand.class);
		verify(store).reserve(captor.capture());
		assertEquals(15, captor.getValue().holdMinutes());
		assertEquals("key-1", captor.getValue().requestKey());
		assertEquals(50, captor.getValue().sourceService().length());
	}

	@Test
	void commitAndGuaranteeRequireOrderId() {
		UUID rid = UUID.randomUUID();
		assertThrows(DomainException.class, () -> manage.commit(tenant, null, "x", rid, null));
		assertThrows(DomainException.class, () -> manage.guarantee(tenant, null, "x", rid, null, UUID.randomUUID()));
	}

	@Test
	void expiresOnlyWhenNoPaymentAndOrderAwaitingOrCancelled() {
		assertTrue(ManageReservations.mayExpire(new Found("AWAITING_PAYMENT", "NONE")));
		assertTrue(ManageReservations.mayExpire(new Found("CANCELLED", "NONE")));
		assertFalse(ManageReservations.mayExpire(new Found("AWAITING_PAYMENT", "PENDING")));
		assertFalse(ManageReservations.mayExpire(new Found("PAID_PENDING_STOCK", "SUCCEEDED")));
		assertFalse(ManageReservations.mayExpire(new Found("COMPLETED", "NONE")));
	}

	@Test
	void schedulerPassExpiresKeepsOrFlagsPerOrderAnswer() {
		ExpiryCandidate expire = new ExpiryCandidate(tenant, UUID.randomUUID(), UUID.randomUUID());
		ExpiryCandidate pending = new ExpiryCandidate(tenant, UUID.randomUUID(), UUID.randomUUID());
		ExpiryCandidate down = new ExpiryCandidate(tenant, UUID.randomUUID(), UUID.randomUUID());
		ExpiryCandidate unknown = new ExpiryCandidate(tenant, UUID.randomUUID(), UUID.randomUUID());
		ExpiryCandidate boom = new ExpiryCandidate(tenant, UUID.randomUUID(), UUID.randomUUID());
		when(store.findExpiryCandidates(50)).thenReturn(List.of(boom, expire, pending, down, unknown));
		when(orders.paymentState(tenant, boom.orderId())).thenThrow(new IllegalStateException("boom"));
		when(orders.paymentState(tenant, expire.orderId())).thenReturn(new Found("AWAITING_PAYMENT", "NONE"));
		when(orders.paymentState(tenant, pending.orderId())).thenReturn(new Found("AWAITING_PAYMENT", "PENDING"));
		when(orders.paymentState(tenant, down.orderId())).thenReturn(new Unreachable("timeout"));
		when(orders.paymentState(tenant, unknown.orderId())).thenReturn(new NotFound());
		when(store.expireIfDue(tenant, expire.reservationId())).thenReturn(true);

		assertEquals(1, manage.expireOverdue(50));

		verify(store).expireIfDue(tenant, expire.reservationId());
		verify(store, never()).expireIfDue(tenant, pending.reservationId());
		verify(store, never()).expireIfDue(tenant, down.reservationId());
		verify(store, never()).expireIfDue(tenant, unknown.reservationId());
		verify(store).markChecked(tenant, pending.reservationId(), false);
		verify(store).markChecked(tenant, down.reservationId(), false);
		verify(store).markChecked(tenant, unknown.reservationId(), true);
	}

	@Test
	void holdMinutesMustBePositive() {
		assertThrows(IllegalStateException.class, () -> new ManageReservations(store, orders, 0));
		verify(store, never()).findExpiryCandidates(anyInt());
		verify(store, never()).markChecked(any(), any(), anyBoolean());
	}
}
