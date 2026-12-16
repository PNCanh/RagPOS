package com.ragpos.product_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.RejectionClass;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class AuthProfileClientTest {

	private HttpServer server;

	@AfterEach
	void tearDown() {
		if (server != null) {
			server.stop(0);
		}
	}

	@Test
	void authenticatesWithCookieOrBearerAndForwardsOnlyAccessTokenCookie() throws IOException {
		UUID userId = UUID.randomUUID();
		UUID tenantId = UUID.randomUUID();
		AtomicReference<String> receivedCookie = new AtomicReference<>();
		AtomicReference<String> receivedAuth = new AtomicReference<>();

		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/api/auth/me", exchange -> {
			try (exchange) {
				receivedCookie.set(exchange.getRequestHeaders().getFirst("Cookie"));
				receivedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
				boolean validCookie = "ragpos_access_token=owner-tok".equals(receivedCookie.get());
				boolean validBearer = "Bearer owner-tok".equals(receivedAuth.get());
				if (!validCookie && !validBearer) {
					exchange.sendResponseHeaders(401, -1);
					return;
				}
				byte[] body = """
						{"userId":"%s","tenantId":"%s","role":"OWNER",
						 "permissions":["product.read","product.manage"],
						 "mustChangePassword":false,"mustSetupPin":false}
						""".formatted(userId, tenantId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		server.start();

		AuthProfileClient client = new AuthProfileClient("http://127.0.0.1:" + server.getAddress().getPort());

		AuthProfileClient.Profile fromCookie = client.authenticate(null, "other_secret=abc; ragpos_access_token=owner-tok; theme=dark");
		assertEquals(userId, fromCookie.userId());
		assertEquals(tenantId, fromCookie.tenantId());
		assertEquals("OWNER", fromCookie.role());
		assertTrue(fromCookie.isOwner());
		assertTrue(fromCookie.allows("product.read"));
		assertFalse(fromCookie.allows("inventory.stock_in"));
		assertEquals("ragpos_access_token=owner-tok", receivedCookie.get());
		assertNull(receivedAuth.get());

		AuthProfileClient.Profile fromBearer = client.authenticate("Bearer owner-tok", null);
		assertEquals(userId, fromBearer.userId());
		assertEquals("Bearer owner-tok", receivedAuth.get());
		assertNull(receivedCookie.get());
	}

	@Test
	void rejectsMissingCredentialsInvalidSessionMissingTenantAndIncompleteOnboarding() throws IOException {
		UUID userId = UUID.randomUUID();
		UUID tenantId = UUID.randomUUID();

		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/api/auth/me", exchange -> {
			try (exchange) {
				String auth = exchange.getRequestHeaders().getFirst("Authorization");
				String json;
				if ("Bearer admin-tok".equals(auth)) {
					json = """
							{"userId":"%s","tenantId":null,"role":"SYSTEM_ADMIN",
							 "permissions":["tenant.manage"],"mustChangePassword":false,"mustSetupPin":false}
							""".formatted(userId);
				} else if ("Bearer must-change-tok".equals(auth)) {
					json = """
							{"userId":"%s","tenantId":"%s","role":"MANAGER",
							 "permissions":["product.read"],"mustChangePassword":true,"mustSetupPin":false}
							""".formatted(userId, tenantId);
				} else if ("Bearer must-pin-tok".equals(auth)) {
					json = """
							{"userId":"%s","tenantId":"%s","role":"MANAGER",
							 "permissions":["product.read"],"mustChangePassword":false,"mustSetupPin":true}
							""".formatted(userId, tenantId);
				} else {
					exchange.sendResponseHeaders(401, -1);
					return;
				}
				byte[] body = json.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		server.start();

		AuthProfileClient client = new AuthProfileClient("http://127.0.0.1:" + server.getAddress().getPort());

		ProductException missing = assertThrows(ProductException.class, () -> client.authenticate(null, null));
		assertEquals(HttpStatus.UNAUTHORIZED, missing.status());
		assertEquals(RejectionClass.AUTH_OR_PERMISSION, missing.rejectionClass());

		ProductException invalid = assertThrows(ProductException.class, () -> client.authenticate("Bearer bad-tok", null));
		assertEquals(HttpStatus.UNAUTHORIZED, invalid.status());
		assertEquals(RejectionClass.AUTH_OR_PERMISSION, invalid.rejectionClass());

		ProductException noTenant = assertThrows(ProductException.class, () -> client.authenticate("Bearer admin-tok", null));
		assertEquals(HttpStatus.FORBIDDEN, noTenant.status());
		assertEquals(RejectionClass.AUTH_OR_PERMISSION, noTenant.rejectionClass());

		ProductException mustChange = assertThrows(ProductException.class, () -> client.authenticate("Bearer must-change-tok", null));
		assertEquals(HttpStatus.FORBIDDEN, mustChange.status());

		ProductException mustPin = assertThrows(ProductException.class, () -> client.authenticate("Bearer must-pin-tok", null));
		assertEquals(HttpStatus.FORBIDDEN, mustPin.status());
	}

	@Test
	void mapsAuthTimeoutAndServerErrorsToTransientServiceUnavailable() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/api/auth/me", exchange -> {
			try (exchange) {
				String auth = exchange.getRequestHeaders().getFirst("Authorization");
				if ("Bearer slow-tok".equals(auth)) {
					try {
						Thread.sleep(500);
					} catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
					exchange.sendResponseHeaders(200, -1);
					return;
				}
				exchange.sendResponseHeaders(500, -1);
			}
		});
		server.start();

		AuthProfileClient client = new AuthProfileClient(
				"http://127.0.0.1:" + server.getAddress().getPort(),
				Duration.ofMillis(200),
				Duration.ofMillis(150));

		ProductException serverError = assertThrows(ProductException.class, () -> client.authenticate("Bearer err-tok", null));
		assertEquals(HttpStatus.SERVICE_UNAVAILABLE, serverError.status());
		assertEquals(RejectionClass.TRANSIENT_OR_UNCERTAIN, serverError.rejectionClass());

		ProductException timeoutError = assertThrows(ProductException.class, () -> client.authenticate("Bearer slow-tok", null));
		assertEquals(HttpStatus.SERVICE_UNAVAILABLE, timeoutError.status());
		assertEquals(RejectionClass.TRANSIENT_OR_UNCERTAIN, timeoutError.rejectionClass());
	}
}
