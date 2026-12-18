package com.ragpos.inventory_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.security.SecurityProperties;
import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort.ReceivedLine;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort.ReturnSnapshot;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ReturnSalesClientTest {

	private HttpServer server;
	private final Map<String, String> seen = new ConcurrentHashMap<>();
	private volatile int status = 200;
	private volatile String body = "";

	@BeforeEach
	void start() throws Exception {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			seen.put("method", exchange.getRequestMethod());
			seen.put("path", exchange.getRequestURI().getPath());
			seen.put("token", String.valueOf(exchange.getRequestHeaders().getFirst("X-Internal-Token")));
			seen.put("tenant", String.valueOf(exchange.getRequestHeaders().getFirst("X-Tenant-Id")));
			seen.put("actor", String.valueOf(exchange.getRequestHeaders().getFirst("X-Actor-User-Id")));
			ByteArrayOutputStream in = new ByteArrayOutputStream();
			exchange.getRequestBody().transferTo(in);
			seen.put("requestBody", in.toString(StandardCharsets.UTF_8));
			byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
			if (bytes.length > 0) {
				exchange.getResponseBody().write(bytes);
			}
			exchange.close();
		});
		server.start();
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	private ReturnSalesClient client(String url) {
		SecurityProperties props = new SecurityProperties();
		props.setInternalSecret("s3cret");
		return new ReturnSalesClient(
				new InternalRestClientFactory(props, "inventory-service", Duration.ofMillis(500), Duration.ofMillis(1000)), url);
	}

	private String url() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	@Test
	void findReturnParsesSnapshotWithEitherReceivedFieldName() {
		UUID tenant = UUID.randomUUID();
		UUID ret = UUID.randomUUID();
		UUID item = UUID.randomUUID();
		body = "{\"returnId\":\"" + ret + "\",\"orderId\":\"" + UUID.randomUUID() + "\",\"orderNumber\":\"ORD-1\","
				+ "\"status\":\"APPROVED\",\"items\":[{\"returnItemId\":\"" + item + "\",\"orderItemId\":\"" + UUID.randomUUID()
				+ "\",\"productId\":\"" + UUID.randomUUID() + "\",\"approvedQuantity\":3,\"alreadyReceivedQuantity\":1,\"x\":1}]}";

		Optional<ReturnSnapshot> snap = client(url()).findReturn(tenant, ret);

		assertEquals("APPROVED", snap.orElseThrow().status());
		assertEquals(new BigDecimal("1"), snap.get().items().get(0).receivedQuantity());
		assertEquals(new BigDecimal("3"), snap.get().items().get(0).approvedQuantity());
		assertEquals("GET", seen.get("method"));
		assertEquals("/internal/returns/" + ret, seen.get("path"));
		assertEquals("s3cret", seen.get("token"));
		assertEquals(tenant.toString(), seen.get("tenant"));
	}

	@Test
	void findReturnMapsNotFoundAndFailures() {
		status = 404;
		assertTrue(client(url()).findReturn(UUID.randomUUID(), UUID.randomUUID()).isEmpty());
		status = 500;
		assertEquals(502, assertThrows(DomainException.class,
				() -> client(url()).findReturn(UUID.randomUUID(), UUID.randomUUID())).getStatus().value());
		String dead = url();
		server.stop(0);
		assertEquals(503, assertThrows(DomainException.class,
				() -> client(dead).findReturn(UUID.randomUUID(), UUID.randomUUID())).getStatus().value());
	}

	@Test
	void reportSendsCumulativeLinesAndKeepsOrder4xxCode() {
		UUID tenant = UUID.randomUUID();
		UUID actor = UUID.randomUUID();
		UUID ret = UUID.randomUUID();
		UUID item = UUID.randomUUID();
		UUID op = UUID.randomUUID();
		status = 204;
		client(url()).reportStockReceived(tenant, actor, ret, List.of(new ReceivedLine(item, new BigDecimal("2.000"))), op);
		assertEquals("POST", seen.get("method"));
		assertEquals("/internal/returns/" + ret + "/stock-received", seen.get("path"));
		assertEquals(actor.toString(), seen.get("actor"));
		assertTrue(seen.get("requestBody").contains(item.toString()));
		assertTrue(seen.get("requestBody").contains(op.toString()));

		status = 409;
		body = "{\"status\":409,\"errorCode\":\"RECEIVED_EXCEEDS_APPROVED\",\"message\":\"m\",\"fieldErrors\":{}}";
		DomainException ex = assertThrows(DomainException.class,
				() -> client(url()).reportStockReceived(tenant, actor, ret, List.of(), op));
		assertEquals("RECEIVED_EXCEEDS_APPROVED", ex.getErrorCode());
		assertEquals(409, ex.getStatus().value());

		status = 503;
		body = "";
		assertEquals(502, assertThrows(DomainException.class,
				() -> client(url()).reportStockReceived(tenant, actor, ret, List.of(), op)).getStatus().value());
	}
}
