package com.ragpos.inventory_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.security.SecurityProperties;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient.Found;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient.NotFound;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient.Unreachable;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SalesHttpClientTest {

	private HttpServer server;
	private final Map<String, String> seen = new ConcurrentHashMap<>();
	private volatile int status = 200;
	private volatile String body = "";

	@BeforeEach
	void start() throws Exception {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			seen.put("path", exchange.getRequestURI().getPath());
			seen.put("token", String.valueOf(exchange.getRequestHeaders().getFirst("X-Internal-Token")));
			seen.put("tenant", String.valueOf(exchange.getRequestHeaders().getFirst("X-Tenant-Id")));
			seen.put("source", String.valueOf(exchange.getRequestHeaders().getFirst("X-Source-Service")));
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

	private SalesHttpClient client(String baseUrl) {
		SecurityProperties props = new SecurityProperties();
		props.setInternalSecret("s3cret");
		return new SalesHttpClient(
				new InternalRestClientFactory(props, "inventory-service", Duration.ofMillis(500), Duration.ofMillis(1000)),
				baseUrl);
	}

	private String baseUrl() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	@Test
	void sendsSharedSecretAndTenantAndParsesState() {
		UUID tenant = UUID.randomUUID();
		UUID order = UUID.randomUUID();
		body = "{\"orderId\":\"" + order + "\",\"orderStatus\":\"AWAITING_PAYMENT\",\"paymentId\":null,\"paymentState\":\"NONE\",\"extra\":1}";

		Found found = assertInstanceOf(Found.class, client(baseUrl()).paymentState(tenant, order));

		assertEquals("AWAITING_PAYMENT", found.orderStatus());
		assertEquals("NONE", found.paymentState());
		assertEquals("/internal/orders/" + order + "/payment-state", seen.get("path"));
		assertEquals("s3cret", seen.get("token"));
		assertEquals(tenant.toString(), seen.get("tenant"));
		assertEquals("inventory-service", seen.get("source"));
	}

	@Test
	void notFoundAndErrorsAreDistinguished() {
		status = 404;
		body = "{\"errorCode\":\"ORDER_NOT_FOUND\"}";
		assertInstanceOf(NotFound.class, client(baseUrl()).paymentState(UUID.randomUUID(), UUID.randomUUID()));

		status = 503;
		assertInstanceOf(Unreachable.class, client(baseUrl()).paymentState(UUID.randomUUID(), UUID.randomUUID()));

		status = 200;
		body = "{}";
		assertInstanceOf(Unreachable.class, client(baseUrl()).paymentState(UUID.randomUUID(), UUID.randomUUID()));
	}

	@Test
	void connectionFailureIsUnreachable() {
		String url = baseUrl();
		server.stop(0);
		assertInstanceOf(Unreachable.class, client(url).paymentState(UUID.randomUUID(), UUID.randomUUID()));
	}
}
