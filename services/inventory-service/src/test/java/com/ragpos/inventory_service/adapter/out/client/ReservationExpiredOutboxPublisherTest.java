package com.ragpos.inventory_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.*;

import com.ragpos.inventory_service.application.port.out.OutboxStore.OutboxEventRecord;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ReservationExpiredOutboxPublisherTest {
	@Test
	void retrySameEnvelopeAfterFailuresAndLostAcknowledgement() throws Exception {
		var mapper = new ObjectMapper();
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		var executor = Executors.newCachedThreadPool();
		server.setExecutor(executor);
		var tenant = UUID.randomUUID();
		var reservation = UUID.randomUUID();
		var order = UUID.randomUUID();
		var credential = UUID.randomUUID().toString();
		var occurred = Instant.parse("2026-12-18T00:10:01Z");
		var payload = Map.of("reservationId", reservation.toString(), "orderId", order.toString(),
				"expiredAt", occurred.minusSeconds(1).toString(), "reasonCode", "EXPIRED");
		var event = new OutboxEventRecord(UUID.randomUUID(), tenant, "RESERVATION_EXPIRED", 1,
				"RESERVATION", reservation, mapper.writeValueAsString(payload), 1, occurred);
		var calls = new AtomicInteger();
		var waiting = new OrderDouble(reservation, true, true);
		var paid = new OrderDouble(reservation, false, true);
		var replaced = new OrderDouble(UUID.randomUUID(), true, true);
		var processing = new OrderDouble(reservation, true, false);
		var unblock = new CountDownLatch(1);
		server.createContext("/internal/orders/events", exchange -> {
			try (exchange) {
				var headers = exchange.getRequestHeaders();
				var body = mapper.readTree(exchange.getRequestBody());
				if (!exchange.getRequestMethod().equals("POST")
						|| !tenant.toString().equals(headers.getFirst("X-Tenant-Id"))
						|| !credential.equals(headers.getFirst("X-Internal-Service-Credential"))
						|| !event.eventId().toString().equals(headers.getFirst("Idempotency-Key"))
						|| !body.equals(mapper.valueToTree(Map.of(
								"eventId", event.eventId(), "tenantId", tenant, "sourceService", "inventory-service",
								"eventType", "RESERVATION_EXPIRED", "schemaVersion", 1, "aggregateType", "RESERVATION",
								"aggregateId", reservation, "occurredAt", occurred.toString(), "payload", payload)))) return;
				int n = calls.incrementAndGet();
				if (n == 1) { exchange.sendResponseHeaders(503, -1); return; }
				for (var receiver : java.util.List.of(waiting, paid, replaced, processing)) {
					receiver.receive(body);
				}
				if (n == 2) {
					try { unblock.await(5, TimeUnit.SECONDS); }
					catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
					return;
				}
				if (n == 3) {
					exchange.sendResponseHeaders(200, 1);
					exchange.getResponseBody().write('!');
					return;
				}
				exchange.sendResponseHeaders(204, -1);
			}
		});
		server.start();
		try {
			var publisher = new ReservationExpiredOutboxPublisher("http://127.0.0.1:" + server.getAddress().getPort(),
					credential, mapper, Duration.ofSeconds(1), Duration.ofMillis(600));
			for (int n = 0; n < 3; n++) assertThrows(RuntimeException.class, () -> publisher.publish(event));
			publisher.publish(event);
			assertEquals(4, calls.get());
			assertEquals(1, waiting.cancellations.get());
			assertEquals(0, paid.cancellations.get());
			assertEquals(0, replaced.cancellations.get());
			assertEquals(0, processing.cancellations.get());
		} finally {
			unblock.countDown();
			server.stop(0);
			executor.shutdownNow();
		}
	}

	// Receiver contract only. The HTTP handler checks the event type, tenant, order and EXPIRED reason first.
	private static final class OrderDouble {
		private final UUID current;
		private final boolean awaitingPayment;
		private final boolean closedUnpaid;
		private final java.util.Set<String> seen = ConcurrentHashMap.newKeySet();
		private final AtomicInteger cancellations = new AtomicInteger();

		OrderDouble(UUID current, boolean awaitingPayment, boolean closedUnpaid) {
			this.current = current;
			this.awaitingPayment = awaitingPayment;
			this.closedUnpaid = closedUnpaid;
		}

		void receive(tools.jackson.databind.JsonNode event) {
			if (awaitingPayment && closedUnpaid
					&& current.toString().equals(event.get("payload").get("reservationId").asString())
					&& seen.add(event.get("eventId").asString())) {
				cancellations.incrementAndGet();
			}
		}
	}
}
