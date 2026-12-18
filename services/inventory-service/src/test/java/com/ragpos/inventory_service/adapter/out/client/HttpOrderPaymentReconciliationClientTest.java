package com.ragpos.inventory_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.*;

import com.ragpos.inventory_service.application.port.out.OrderPaymentReconciliationClient.VerificationOutcome;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class HttpOrderPaymentReconciliationClientTest {
	@Test
	void replayAfterResponseLossAndRejectUncertainResponses() throws Exception {
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		var tenant = UUID.randomUUID();
		var reservation = UUID.randomUUID();
		var order = UUID.randomUUID();
		var key = "close-unpaid:" + reservation;
		var credential = UUID.randomUUID().toString();
		var keys = ConcurrentHashMap.newKeySet();
		var calls = new AtomicInteger();
		var unblock = new CountDownLatch(1);
		server.createContext("/internal/orders/" + order + "/verify-and-close-unpaid", exchange -> {
			try (exchange) {
				var headers = exchange.getRequestHeaders();
				var body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
				if (!exchange.getRequestMethod().equals("POST") || !body.contains(tenant.toString())
						|| !body.contains(reservation.toString()) || !body.contains(order.toString())
						|| !tenant.toString().equals(headers.getFirst("X-Tenant-Id"))
						|| !credential.equals(headers.getFirst("X-Internal-Service-Credential"))) return;
				keys.add(headers.getFirst("Idempotency-Key"));
				int n = calls.incrementAndGet();
				if (n == 1) return; // remote recorded the key but the connection closed before the response
				if (n == 6) {
					try { unblock.await(5, TimeUnit.SECONDS); }
					catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
					return;
				}
				byte[] response = switch (n) {
					case 2 -> "{\"outcome\":\"CLOSED_UNPAID\"}".getBytes();
					case 3 -> "{\"outcome\":\"PROCESSING\"}".getBytes();
					case 4 -> "{}".getBytes();
					default -> "broken".getBytes();
				};
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, response.length);
				exchange.getResponseBody().write(response);
			}
		});
		server.start();
		try {
			String url = "http://127.0.0.1:" + server.getAddress().getPort();
			var disabled = new HttpOrderPaymentReconciliationClient(url, credential, false);
			assertEquals(VerificationOutcome.INDETERMINATE, disabled.verifyAndCloseUnpaid(tenant, order, reservation, key));
			assertEquals(0, calls.get());
			var client = new HttpOrderPaymentReconciliationClient(url, credential, true);
			assertEquals(VerificationOutcome.INDETERMINATE, client.verifyAndCloseUnpaid(tenant, order, reservation, key));
			assertEquals(VerificationOutcome.CLOSED_UNPAID, client.verifyAndCloseUnpaid(tenant, order, reservation, key));
			assertEquals(java.util.Set.of("close-unpaid:" + reservation), keys);
			assertEquals(VerificationOutcome.UNKNOWN, client.verifyAndCloseUnpaid(tenant, order, reservation, key));
			for (int i = 0; i < 2; i++) {
				assertEquals(VerificationOutcome.INDETERMINATE, client.verifyAndCloseUnpaid(tenant, order, reservation, key));
			}
			var shortTimeout = new HttpOrderPaymentReconciliationClient(url, credential, Duration.ofSeconds(1), Duration.ofMillis(300));
			assertEquals(VerificationOutcome.INDETERMINATE, shortTimeout.verifyAndCloseUnpaid(tenant, order, reservation, key));
			assertEquals(6, calls.get());
			assertEquals(java.util.Set.of(key), keys);
		} finally {
			unblock.countDown();
			server.stop(0);
		}
	}
}
