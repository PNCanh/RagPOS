package com.ragpos.inventory_service.application.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ragpos.inventory_service.application.port.out.OutboxEventPublisher;
import com.ragpos.inventory_service.application.port.out.OutboxStore;
import com.ragpos.inventory_service.application.port.out.OutboxStore.OutboxEventRecord;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DispatchOutboxEventsTest {

	@Test
	void publishesSuccessesAndAppliesCappedExponentialBackoffOnTransientFailure() {
		Instant fixedNow = Instant.parse("2026-12-14T10:00:00Z");
		OutboxStore store = mock(OutboxStore.class);
		OutboxEventPublisher publisher = mock(OutboxEventPublisher.class);
		DispatchOutboxEvents dispatcher = new DispatchOutboxEvents(
				store, List.of(publisher), Clock.fixed(fixedNow, ZoneOffset.UTC));

		OutboxEventRecord okEvent = new OutboxEventRecord(
				UUID.randomUUID(), UUID.randomUUID(), "STOCK_BALANCE_CHANGED", 1, "STOCK_VOUCHER", UUID.randomUUID(), "{}", 1, Instant.EPOCH);
		OutboxEventRecord failingEvent = new OutboxEventRecord(
				UUID.randomUUID(), UUID.randomUUID(), "DAMAGE_LOSS_STOCK_OUT_ALERT", 1, "INVENTORY_ALERT", UUID.randomUUID(), "{}", 3, Instant.EPOCH);

		when(store.claimDueBatch(eq(50), eq(fixedNow), any())).thenReturn(List.of(okEvent, failingEvent));
		when(publisher.supports("STOCK_BALANCE_CHANGED")).thenReturn(true);
		when(publisher.supports("DAMAGE_LOSS_STOCK_OUT_ALERT")).thenReturn(true);
		when(store.markPublished(okEvent.eventId(), okEvent.attemptCount())).thenReturn(true);
		doThrow(new RuntimeException("Downstream unavailable")).when(publisher).publish(failingEvent);

		assertEquals(1, dispatcher.dispatchDueEvents());
		verify(store).markPublished(okEvent.eventId(), okEvent.attemptCount());
		// attemptCount 3 -> 15s << 2 = 60s
		verify(store).markRetry(failingEvent.eventId(), failingEvent.attemptCount(), fixedNow.plusSeconds(60));
		assertEquals(Duration.ofSeconds(15), DispatchOutboxEvents.computeBackoff(1));
		assertEquals(Duration.ofSeconds(30), DispatchOutboxEvents.computeBackoff(2));
		assertEquals(Duration.ofSeconds(60), DispatchOutboxEvents.computeBackoff(3));
		assertEquals(Duration.ofSeconds(300), DispatchOutboxEvents.computeBackoff(10));
	}

	@Test
	void d407NeverMarksPublishedWhenNoConsumerExistsOrWhenLeaseFencingFails() {
		Instant fixedNow = Instant.parse("2026-12-14T10:00:00Z");
		OutboxStore store = mock(OutboxStore.class);
		DispatchOutboxEvents noConsumerDispatcher = new DispatchOutboxEvents(
				store, List.of(new com.ragpos.inventory_service.adapter.out.client.Phase1OutboxEventPublisher()),
				Clock.fixed(fixedNow, ZoneOffset.UTC));

		OutboxEventRecord pendingEvent = new OutboxEventRecord(
				UUID.randomUUID(), UUID.randomUUID(), "STOCK_BALANCE_CHANGED", 1, "STOCK_VOUCHER", UUID.randomUUID(), "{}", 1, Instant.EPOCH);
		when(store.claimDueBatch(eq(50), eq(fixedNow), any())).thenReturn(List.of(pendingEvent));

		assertEquals(0, noConsumerDispatcher.dispatchDueEvents());
		verify(store, org.mockito.Mockito.never()).markPublished(any(), org.mockito.Mockito.anyInt());
		verify(store).markDeferredNoConsumer(pendingEvent.eventId(), 1, fixedNow.plus(Duration.ofMinutes(10)));
	}
}
