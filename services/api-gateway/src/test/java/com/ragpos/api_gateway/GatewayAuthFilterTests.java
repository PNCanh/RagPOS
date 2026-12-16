package com.ragpos.api_gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewayAuthFilterTests {

	private static final String TEST_JWT_SECRET = "test-only-gateway-jwt-secret-key-at-least-32-bytes!";
	private static final String TEST_INTERNAL_SECRET = "test-internal-secret";
	private static final UUID AUTHORITATIVE_USER_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
	private static final UUID AUTHORITATIVE_TENANT_ID = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
	private static final UUID AUTHORITATIVE_SESSION_ID = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");

	private static HttpServer authService;
	private static HttpServer orderService;
	private static HttpServer inventoryService;
	private static final AtomicReference<VerifyMode> verifyMode = new AtomicReference<>(VerifyMode.VALID);
	private static final AtomicBoolean mustChangePasswordFlag = new AtomicBoolean(false);
	private static final AtomicBoolean mustSetupPinFlag = new AtomicBoolean(false);

	private final ObjectMapper objectMapper = new ObjectMapper();

	@LocalServerPort
	int port;

	enum VerifyMode {
		VALID,
		REVOKED,
		SERVER_ERROR,
		UNREACHABLE
	}

	@DynamicPropertySource
	static void configureDownstream(DynamicPropertyRegistry registry) throws IOException {
		authService = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		authService.createContext("/internal/auth/verify-session", exchange -> {
			try (exchange) {
				VerifyMode mode = verifyMode.get();
				if (mode == VerifyMode.SERVER_ERROR) {
					exchange.sendResponseHeaders(500, -1);
					return;
				}
				String secret = exchange.getRequestHeaders().getFirst("X-Internal-Secret");
				if (!TEST_INTERNAL_SECRET.equals(secret)) {
					exchange.sendResponseHeaders(401, -1);
					return;
				}
				String bodyJson;
				if (mode == VerifyMode.REVOKED) {
					bodyJson = """
							{
							  "valid": false,
							  "reason": "SESSION_REVOKED",
							  "sessionId": "%s",
							  "userId": "%s",
							  "tenantId": "%s",
							  "roleCode": "OWNER",
							  "permissions": [],
							  "mustChangePassword": false,
							  "mustSetupPin": false
							}
							""".formatted(AUTHORITATIVE_SESSION_ID, AUTHORITATIVE_USER_ID, AUTHORITATIVE_TENANT_ID);
				} else {
					bodyJson = """
							{
							  "valid": true,
							  "reason": null,
							  "sessionId": "%s",
							  "userId": "%s",
							  "tenantId": "%s",
							  "roleCode": "MANAGER",
							  "permissions": ["orders.read", "inventory.view"],
							  "mustChangePassword": %s,
							  "mustSetupPin": %s
							}
							""".formatted(
							AUTHORITATIVE_SESSION_ID,
							AUTHORITATIVE_USER_ID,
							AUTHORITATIVE_TENANT_ID,
							mustChangePasswordFlag.get(),
							mustSetupPinFlag.get()
					);
				}
				byte[] bytes = bodyJson.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		authService.createContext("/api/auth/", exchange -> {
			try (exchange) {
				String echo = String.join("|",
						exchange.getRequestMethod(),
						exchange.getRequestURI().toString(),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-User-Id")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-Tenant-Id")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-User-Permissions")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-Gateway-Secret")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-Internal-Secret"))
				);
				byte[] bytes = echo.getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		authService.start();

		orderService = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		orderService.createContext("/api/orders", exchange -> {
			try (exchange) {
				String echo = String.join("|",
						exchange.getRequestMethod(),
						exchange.getRequestURI().toString(),
						String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-User-Id")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-Tenant-Id")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-User-Role")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-User-Permissions")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-Session-Id")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-Gateway-Secret")),
						String.valueOf(exchange.getRequestHeaders().getFirst("X-Internal-Secret"))
				);
				byte[] bytes = echo.getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		orderService.start();

		inventoryService = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		inventoryService.createContext("/api/inventory", exchange -> {
			try (exchange) {
				byte[] bytes = exchange.getRequestURI().toString().getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		inventoryService.start();

		registry.add("AUTHENTICATION_SERVICE_URL", () -> "http://127.0.0.1:" + authService.getAddress().getPort());
		registry.add("ORDER_SERVICE_URL", () -> "http://127.0.0.1:" + orderService.getAddress().getPort());
		registry.add("INVENTORY_SERVICE_URL", () -> "http://127.0.0.1:" + inventoryService.getAddress().getPort());
		registry.add("ragpos.gateway.jwt.secret", () -> TEST_JWT_SECRET);
		registry.add("ragpos.gateway.internal.secret", () -> TEST_INTERNAL_SECRET);
		registry.add("ragpos.gateway.cors.allowed-origins", () -> "http://localhost:3000");
	}

	@AfterAll
	static void stopServers() {
		if (authService != null) {
			authService.stop(0);
		}
		if (orderService != null) {
			orderService.stop(0);
		}
		if (inventoryService != null) {
			inventoryService.stop(0);
		}
	}

	@BeforeEach
	void resetDefaults() {
		verifyMode.set(VerifyMode.VALID);
		mustChangePasswordFlag.set(false);
		mustSetupPinFlag.set(false);
	}

	@Test
	void publicWhitelistAllowsUnauthenticatedRequestsAndStripsSpoofedHeaders() throws Exception {
		try (HttpClient client = HttpClient.newHttpClient()) {
			var loginRequest = HttpRequest.newBuilder(URI.create(url("/api/auth/login")))
					.header("X-Tenant-Id", "99999999-9999-9999-9999-999999999999")
					.header("X-User-Permissions", "*")
					.header("X-Gateway-Secret", "forged")
					.header("X-Internal-Secret", "forged")
					.POST(HttpRequest.BodyPublishers.ofString("{}"))
					.build();
			var loginResponse = client.send(loginRequest, HttpResponse.BodyHandlers.ofString());
			assertEquals(200, loginResponse.statusCode());
			assertEquals("POST|/api/auth/login|null|null|null|null|null", loginResponse.body());

			var registerResponse = client.send(
					HttpRequest.newBuilder(URI.create(url("/api/auth/register")))
							.POST(HttpRequest.BodyPublishers.ofString("{}"))
							.build(),
					HttpResponse.BodyHandlers.ofString()
			);
			assertEquals(200, registerResponse.statusCode());

			assertEquals(200, client.send(
					HttpRequest.newBuilder(URI.create(url("/actuator/health"))).GET().build(),
					HttpResponse.BodyHandlers.ofString()
			).statusCode());

			assertEquals(200, client.send(
					HttpRequest.newBuilder(URI.create(url("/swagger-ui/index.html"))).GET().build(),
					HttpResponse.BodyHandlers.ofString()
			).statusCode());

			assertEquals(200, client.send(
					HttpRequest.newBuilder(URI.create(url("/v3/api-docs/swagger-config"))).GET().build(),
					HttpResponse.BodyHandlers.ofString()
			).statusCode());
		}
	}

	@Test
	void blocksInternalEndpointsExplicitly() throws Exception {
		String jwt = createJwt(TEST_JWT_SECRET, Instant.now().plusSeconds(300));
		try (HttpClient client = HttpClient.newHttpClient()) {
			for (String path : List.of("/internal/auth/verify-session", "/internal/inventory/test")) {
				var response = client.send(
						HttpRequest.newBuilder(URI.create(url(path)))
								.header("Authorization", "Bearer " + jwt)
								.GET()
								.build(),
						HttpResponse.BodyHandlers.ofString()
				);
				assertEquals(404, response.statusCode());
				JsonNode json = objectMapper.readTree(response.body());
				assertEquals("NOT_FOUND", json.get("code").asString());
			}
		}
	}

	@Test
	void rejectsMissingInvalidSignatureAndExpiredTokens() throws Exception {
		try (HttpClient client = HttpClient.newHttpClient()) {
			var missingResp = client.send(
					HttpRequest.newBuilder(URI.create(url("/api/orders"))).GET().build(),
					HttpResponse.BodyHandlers.ofString()
			);
			assertEquals(401, missingResp.statusCode());
			assertEquals("MISSING_ACCESS_TOKEN", objectMapper.readTree(missingResp.body()).get("code").asString());

			String wrongSigJwt = createJwt("wrong-secret-key-that-is-definitely-over-32-bytes!", Instant.now().plusSeconds(300));
			var wrongSigResp = client.send(
					HttpRequest.newBuilder(URI.create(url("/api/orders")))
							.header("Authorization", "Bearer " + wrongSigJwt)
							.GET()
							.build(),
					HttpResponse.BodyHandlers.ofString()
			);
			assertEquals(401, wrongSigResp.statusCode());
			assertEquals("INVALID_TOKEN", objectMapper.readTree(wrongSigResp.body()).get("code").asString());

			String expiredJwt = createJwt(TEST_JWT_SECRET, Instant.now().minusSeconds(60));
			var expiredResp = client.send(
					HttpRequest.newBuilder(URI.create(url("/api/orders")))
							.header("Authorization", "Bearer " + expiredJwt)
							.GET()
							.build(),
					HttpResponse.BodyHandlers.ofString()
			);
			assertEquals(401, expiredResp.statusCode());
			assertEquals("INVALID_TOKEN", objectMapper.readTree(expiredResp.body()).get("code").asString());
		}
	}

	@Test
	void enforcesInstantRevocationAndFailClosedAuthServiceUnavailable() throws Exception {
		String jwt = createJwt(TEST_JWT_SECRET, Instant.now().plusSeconds(300));
		try (HttpClient client = HttpClient.newHttpClient()) {
			verifyMode.set(VerifyMode.REVOKED);
			var revokedResp = client.send(
					HttpRequest.newBuilder(URI.create(url("/api/orders")))
							.header("Authorization", "Bearer " + jwt)
							.GET()
							.build(),
					HttpResponse.BodyHandlers.ofString()
			);
			assertEquals(401, revokedResp.statusCode());
			assertEquals("SESSION_REVOKED", objectMapper.readTree(revokedResp.body()).get("code").asString());

			verifyMode.set(VerifyMode.SERVER_ERROR);
			var errorResp = client.send(
					HttpRequest.newBuilder(URI.create(url("/api/orders")))
							.header("Authorization", "Bearer " + jwt)
							.GET()
							.build(),
					HttpResponse.BodyHandlers.ofString()
			);
			assertEquals(503, errorResp.statusCode());
			assertEquals("AUTH_SERVICE_UNAVAILABLE", objectMapper.readTree(errorResp.body()).get("code").asString());
		}
	}

	@Test
	void enforcesMustChangePasswordAndMustSetupPinRestrictions() throws Exception {
		String jwt = createJwt(TEST_JWT_SECRET, Instant.now().plusSeconds(300));
		try (HttpClient client = HttpClient.newHttpClient()) {
			mustChangePasswordFlag.set(true);
			var blockedOrder = client.send(
					HttpRequest.newBuilder(URI.create(url("/api/orders")))
							.header("Authorization", "Bearer " + jwt)
							.GET()
							.build(),
					HttpResponse.BodyHandlers.ofString()
			);
			assertEquals(403, blockedOrder.statusCode());
			assertEquals("PASSWORD_CHANGE_REQUIRED", objectMapper.readTree(blockedOrder.body()).get("code").asString());

			for (String allowedPath : List.of("/api/auth/me", "/api/auth/logout", "/api/auth/password/change")) {
				var builder = HttpRequest.newBuilder(URI.create(url(allowedPath)))
						.header("Authorization", "Bearer " + jwt);
				if (allowedPath.equals("/api/auth/me")) {
					builder.GET();
				} else {
					builder.POST(HttpRequest.BodyPublishers.ofString("{}"));
				}
				assertEquals(200, client.send(builder.build(), HttpResponse.BodyHandlers.ofString()).statusCode());
			}

			mustChangePasswordFlag.set(false);
			mustSetupPinFlag.set(true);
			var blockedForPin = client.send(
					HttpRequest.newBuilder(URI.create(url("/api/orders")))
							.header("Authorization", "Bearer " + jwt)
							.GET()
							.build(),
					HttpResponse.BodyHandlers.ofString()
			);
			assertEquals(403, blockedForPin.statusCode());
			assertEquals("PIN_SETUP_REQUIRED", objectMapper.readTree(blockedForPin.body()).get("code").asString());

			var allowedPinSetup = client.send(
					HttpRequest.newBuilder(URI.create(url("/api/auth/pin/setup")))
							.header("Authorization", "Bearer " + jwt)
							.POST(HttpRequest.BodyPublishers.ofString("{}"))
							.build(),
					HttpResponse.BodyHandlers.ofString()
			);
			assertEquals(200, allowedPinSetup.statusCode());
		}
	}

	@Test
	void stripsSpoofedHeadersAndBridgesCookieToBearer() throws Exception {
		String jwt = createJwt(TEST_JWT_SECRET, Instant.now().plusSeconds(300));
		try (HttpClient client = HttpClient.newHttpClient()) {
			var request = HttpRequest.newBuilder(URI.create(url("/api/orders?page=2")))
					.header("Cookie", "ragpos_access_token=" + jwt)
					.header("X-Tenant-Id", "99999999-9999-9999-9999-999999999999")
					.header("X-User-Id", "99999999-9999-9999-9999-999999999999")
					.header("X-User-Role", "SYSTEM_ADMIN")
					.header("X-User-Permissions", "*")
					.header("X-Gateway-Secret", "spoofed")
					.header("X-Internal-Secret", "spoofed")
					.GET()
					.build();
			var response = client.send(request, HttpResponse.BodyHandlers.ofString());
			assertEquals(200, response.statusCode());
			assertEquals(
					"GET|/api/orders?page=2|Bearer " + jwt + "|" + AUTHORITATIVE_USER_ID + "|"
							+ AUTHORITATIVE_TENANT_ID + "|MANAGER|orders.read,inventory.view|"
							+ AUTHORITATIVE_SESSION_ID + "|" + TEST_INTERNAL_SECRET + "|null",
					response.body()
			);
		}
	}

	@Test
	void enforcesCsrfOriginGuardAndCorsOnCookieMutatingRequests() throws Exception {
		String jwt = createJwt(TEST_JWT_SECRET, Instant.now().plusSeconds(300));
		try (HttpClient client = HttpClient.newHttpClient()) {
			var evilOriginResp = client.send(
					HttpRequest.newBuilder(URI.create(url("/api/orders")))
							.header("Cookie", "ragpos_access_token=" + jwt)
							.header("Origin", "https://evil.example")
							.POST(HttpRequest.BodyPublishers.noBody())
							.build(),
					HttpResponse.BodyHandlers.ofString()
			);
			assertEquals(403, evilOriginResp.statusCode());
			assertEquals("CSRF_ORIGIN_REJECTED", objectMapper.readTree(evilOriginResp.body()).get("code").asString());

			var crossSiteFetchResp = client.send(
					HttpRequest.newBuilder(URI.create(url("/api/orders")))
							.header("Cookie", "ragpos_access_token=" + jwt)
							.header("Sec-Fetch-Site", "cross-site")
							.POST(HttpRequest.BodyPublishers.noBody())
							.build(),
					HttpResponse.BodyHandlers.ofString()
			);
			assertEquals(403, crossSiteFetchResp.statusCode());
			assertEquals("CSRF_ORIGIN_REJECTED", objectMapper.readTree(crossSiteFetchResp.body()).get("code").asString());

			var allowedOriginResp = client.send(
					HttpRequest.newBuilder(URI.create(url("/api/orders")))
							.header("Cookie", "ragpos_access_token=" + jwt)
							.header("Origin", "http://localhost:3000")
							.POST(HttpRequest.BodyPublishers.noBody())
							.build(),
					HttpResponse.BodyHandlers.ofString()
			);
			assertEquals(200, allowedOriginResp.statusCode());
			assertEquals("http://localhost:3000", allowedOriginResp.headers().firstValue("Access-Control-Allow-Origin").orElse(null));
			assertEquals("true", allowedOriginResp.headers().firstValue("Access-Control-Allow-Credentials").orElse(null));
		}
	}

	@Test
	void forwardsFullInventoryPathWithoutStripPrefix() throws Exception {
		String jwt = createJwt(TEST_JWT_SECRET, Instant.now().plusSeconds(300));
		try (HttpClient client = HttpClient.newHttpClient()) {
			var response = client.send(
					HttpRequest.newBuilder(URI.create(url("/api/inventory/balances?page=1")))
							.header("Authorization", "Bearer " + jwt)
							.GET()
							.build(),
					HttpResponse.BodyHandlers.ofString()
			);
			assertEquals(200, response.statusCode());
			assertTrue(response.body().startsWith("/api/inventory/balances"));
		}
	}

	private String url(String path) {
		return "http://127.0.0.1:" + port + path;
	}

	private static String createJwt(String secret, Instant expiresAt) {
		Instant now = Instant.now();
		return Jwts.builder()
				.issuer("ragpos-auth")
				.subject(AUTHORITATIVE_USER_ID.toString())
				.issuedAt(Date.from(now.minusSeconds(10)))
				.expiration(Date.from(expiresAt))
				.claim("user_id", AUTHORITATIVE_USER_ID.toString())
				.claim("tenant_id", AUTHORITATIVE_TENANT_ID.toString())
				.claim("role", "OWNER")
				.claim("permissions", List.of("orders.read"))
				.claim("sid", AUTHORITATIVE_SESSION_ID.toString())
				.claim("user_auth_version", 1L)
				.claim("tenant_auth_version", 1L)
				.signWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
				.compact();
	}
}
