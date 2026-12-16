package com.ragpos.api_gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiGatewayApplicationTests {

	private static final String TEST_JWT_SECRET = "test-only-gateway-jwt-secret-key-at-least-32-bytes!";
	private static final String TEST_INTERNAL_SECRET = "test-internal-secret";
	private static final UUID USER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
	private static final UUID TENANT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
	private static final UUID SESSION_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");

	private static HttpServer orderService;
	private static HttpServer authService;

	@LocalServerPort
	int port;

	@DynamicPropertySource
	static void configureDownstream(DynamicPropertyRegistry registry) throws IOException {
		orderService = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		orderService.createContext("/api/orders", exchange -> {
			try (exchange) {
				String response = String.join("|", exchange.getRequestMethod(), exchange.getRequestURI().toString(),
						String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")),
						String.valueOf(exchange.getRequestHeaders().getFirst("Idempotency-Key")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-User-Id")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-Tenant-Id")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-Gateway-Secret")));
				byte[] body = response.getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		orderService.start();

		authService = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		authService.createContext("/internal/auth/verify-session", exchange -> {
			try (exchange) {
				String secret = exchange.getRequestHeaders().getFirst("X-Internal-Secret");
				if (!TEST_INTERNAL_SECRET.equals(secret)) {
					exchange.sendResponseHeaders(401, -1);
					return;
				}
				String payload = """
						{
						  "valid": true,
						  "reason": null,
						  "sessionId": "%s",
						  "userId": "%s",
						  "tenantId": "%s",
						  "roleCode": "OWNER",
						  "permissions": ["orders.read", "orders.write"],
						  "mustChangePassword": false,
						  "mustSetupPin": false
						}
						""".formatted(SESSION_ID, USER_ID, TENANT_ID);
				byte[] body = payload.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		authService.start();

		registry.add("ORDER_SERVICE_URL", () -> "http://127.0.0.1:" + orderService.getAddress().getPort());
		registry.add("AUTHENTICATION_SERVICE_URL", () -> "http://127.0.0.1:" + authService.getAddress().getPort());
		registry.add("ragpos.gateway.jwt.secret", () -> TEST_JWT_SECRET);
		registry.add("ragpos.gateway.internal.secret", () -> TEST_INTERNAL_SECRET);
	}

	@AfterAll
	static void stopDownstream() {
		if (orderService != null) {
			orderService.stop(0);
		}
		if (authService != null) {
			authService.stop(0);
		}
	}

	@Test
	void contextLoads() {
	}

	@Test
	void forwardsOrderPathsQueryAndHeaders() throws Exception {
		String jwt = createValidJwt();
		try (HttpClient client = HttpClient.newHttpClient()) {
			var list = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/orders?page=1"))
					.header("Authorization", "Bearer " + jwt).GET().build();
			var response = client.send(list, HttpResponse.BodyHandlers.ofString());
			assertEquals(200, response.statusCode());
			assertEquals(
					"GET|/api/orders?page=1|Bearer " + jwt + "|null|" + USER_ID + "|" + TENANT_ID + "|" + TEST_INTERNAL_SECRET,
					response.body()
			);

			String path = "/api/orders/22b8bb18-58a5-47a8-89b3-315ea11ea430/payments/cash";
			var checkout = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
					.header("Authorization", "Bearer " + jwt).header("Idempotency-Key", "demo-key")
					.POST(HttpRequest.BodyPublishers.noBody()).build();
			response = client.send(checkout, HttpResponse.BodyHandlers.ofString());
			assertEquals(200, response.statusCode());
			assertEquals(
					"POST|" + path + "|Bearer " + jwt + "|demo-key|" + USER_ID + "|" + TENANT_ID + "|" + TEST_INTERNAL_SECRET,
					response.body()
			);
		}
	}

	private static String createValidJwt() {
		Instant now = Instant.now();
		return Jwts.builder()
				.issuer("ragpos-auth")
				.subject(USER_ID.toString())
				.issuedAt(Date.from(now))
				.expiration(Date.from(now.plusSeconds(300)))
				.claim("user_id", USER_ID.toString())
				.claim("tenant_id", TENANT_ID.toString())
				.claim("role", "OWNER")
				.claim("permissions", List.of("orders.read", "orders.write"))
				.claim("sid", SESSION_ID.toString())
				.claim("user_auth_version", 1L)
				.claim("tenant_auth_version", 1L)
				.signWith(Keys.hmacShaKeyFor(TEST_JWT_SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
				.compact();
	}

}
