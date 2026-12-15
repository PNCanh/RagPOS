package com.ragpos.product_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ragpos.product_service.adapter.in.web.CredentialMapServiceCallerVerifier;
import com.ragpos.product_service.application.port.out.InventoryProvisionClient.OperationReconcileOutcome;
import com.ragpos.product_service.application.port.out.InventoryProvisionClient.ProvisionOutcome;
import com.ragpos.product_service.domain.model.InitialStockIntentType;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class HttpInventoryProvisionClientTest {

	private HttpServer server;

	@AfterEach
	void tearDown() {
		if (server != null) {
			server.stop(0);
		}
	}

	@Test
	void enforcesD304StatusClassificationAndD305EvidenceContract() throws IOException {
		UUID tenantId = UUID.randomUUID();
		UUID productId = UUID.randomUUID();
		UUID actorId = UUID.randomUUID();
		UUID voucherId = UUID.randomUUID();
		AtomicReference<String> receivedCred = new AtomicReference<>();

		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/internal/inventory/balances/initialize", exchange -> {
			try (exchange) {
				receivedCred.set(exchange.getRequestHeaders().getFirst(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER));
				String req = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				if (req.contains("key-zero-missing-body")) {
					exchange.sendResponseHeaders(200, -1);
					return;
				}
				byte[] ok = """
						{"tenantId":"%s","productId":"%s","operationType":"INIT_ZERO_BALANCE","status":"SUCCEEDED"}
						""".formatted(tenantId, productId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, ok.length);
				exchange.getResponseBody().write(ok);
			}
		});
		server.createContext("/internal/inventory/initial-stock", exchange -> {
			try (exchange) {
				String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				if (body.contains("key-already")) {
					byte[] err = """
							{"code":"INITIAL_STOCK_ALREADY_RECORDED","rejectionClass":"DEFINITIVE_BUSINESS_REJECTION",
							 "existingVoucherId":"%s","tenantId":"%s","productId":"%s","operationType":"INITIAL_STOCK","isInitialStock":true}
							""".formatted(voucherId, tenantId, productId).getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(409, err.length);
					exchange.getResponseBody().write(err);
					return;
				}
				if (body.contains("key-403")) {
					exchange.sendResponseHeaders(403, -1);
					return;
				}
				if (body.contains("key-202")) {
					exchange.sendResponseHeaders(202, -1);
					return;
				}
				if (body.contains("key-302")) {
					exchange.getResponseHeaders().set("Location", "/elsewhere");
					exchange.sendResponseHeaders(302, -1);
					return;
				}
				if (body.contains("key-400-no-definitive")) {
					byte[] err = """
							{"code":"IDEMPOTENCY_CONFLICT","rejectionClass":"IDEMPOTENCY_CONFLICT","message":"Payload differs"}
							""".getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(400, err.length);
					exchange.getResponseBody().write(err);
					return;
				}
				if (body.contains("key-400-plain")) {
					byte[] err = "{\"code\":\"SOME_400\",\"message\":\"No rejectionClass\"}".getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(400, err.length);
					exchange.getResponseBody().write(err);
					return;
				}
				if (body.contains("key-400-definitive")) {
					byte[] err = """
							{"code":"INVALID_SCALE","rejectionClass":"DEFINITIVE_BUSINESS_REJECTION","message":"Sai scale"}
							""".getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(400, err.length);
					exchange.getResponseBody().write(err);
					return;
				}
				if (body.contains("key-malformed-json")) {
					byte[] err = "not-json".getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(422, err.length);
					exchange.getResponseBody().write(err);
					return;
				}
				if (body.contains("key-500-definitive-lie")) {
					byte[] err = """
							{"code":"BAD_STATE","rejectionClass":"DEFINITIVE_BUSINESS_REJECTION","message":"SELECT * FROM secret"}
							""".getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(500, err.length);
					exchange.getResponseBody().write(err);
					return;
				}
				if (body.contains("key-wrong-tenant")) {
					byte[] ok = """
							{"tenantId":"%s","productId":"%s","operationType":"INITIAL_STOCK","status":"SUCCEEDED","voucherId":"%s"}
							""".formatted(UUID.randomUUID(), productId, voucherId).getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(200, ok.length);
					exchange.getResponseBody().write(ok);
					return;
				}
				if (body.contains("key-count-lock")) {
					byte[] err = """
							{"code":"PRODUCT_COUNT_IN_PROGRESS","rejectionClass":"DEFINITIVE_BUSINESS_REJECTION","message":"Đang kiểm kê"}
							""".getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(409, err.length);
					exchange.getResponseBody().write(err);
					return;
				}
				byte[] ok = """
						{"tenantId":"%s","productId":"%s","operationType":"INITIAL_STOCK","status":"SUCCEEDED","voucherId":"%s"}
						""".formatted(tenantId, productId, voucherId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, ok.length);
				exchange.getResponseBody().write(ok);
			}
		});
		server.createContext("/internal/inventory/operations/INITIAL_STOCK/", exchange -> {
			try (exchange) {
				byte[] ok = """
						{"operationType":"INITIAL_STOCK","status":"SUCCEEDED","voucherId":"%s","tenantId":"%s","productId":"%s","isInitialStock":true}
						""".formatted(voucherId, tenantId, productId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, ok.length);
				exchange.getResponseBody().write(ok);
			}
		});
		server.start();

		HttpInventoryProvisionClient client = new HttpInventoryProvisionClient(
				"http://127.0.0.1:" + server.getAddress().getPort(),
				"prod-svc-secret",
				Duration.ofSeconds(1),
				Duration.ofSeconds(1),
				new ObjectMapper());

		ProvisionOutcome zeroRes = client.initializeZeroBalance(tenantId, productId, "init0:" + productId + ":v1");
		assertNull(assertInstanceOf(ProvisionOutcome.Succeeded.class, zeroRes).voucherId());
		assertEquals("prod-svc-secret", receivedCred.get());

		// Empty 200 without tenant/product/operationType evidence must NOT silently succeed (D3-05)
		assertInstanceOf(ProvisionOutcome.TransientFailure.class,
				client.initializeZeroBalance(tenantId, productId, "key-zero-missing-body"));

		ProvisionOutcome posRes = client.recordPositiveInitialStock(tenantId, productId, actorId, new BigDecimal("5"), "key-ok");
		assertEquals(voucherId, assertInstanceOf(ProvisionOutcome.Succeeded.class, posRes).voucherId());

		ProvisionOutcome alreadyRes = client.recordPositiveInitialStock(tenantId, productId, actorId, new BigDecimal("5"), "key-already");
		var already = assertInstanceOf(ProvisionOutcome.AlreadyRecorded.class, alreadyRes);
		assertEquals(voucherId, already.existingVoucherId());
		assertEquals(tenantId, already.verifiedTenantId());
		assertEquals(productId, already.verifiedProductId());
		assertEquals("INITIAL_STOCK", already.operationType());
		assertTrue(Boolean.TRUE.equals(already.isInitialStock()));

		// D3-04 checks: 403, 202, 302, malformed 422, 400 without DEFINITIVE_BUSINESS_REJECTION, and wrong tenant in 200 are TransientFailure
		assertInstanceOf(ProvisionOutcome.TransientFailure.class,
				client.recordPositiveInitialStock(tenantId, productId, actorId, new BigDecimal("5"), "key-403"));
		assertInstanceOf(ProvisionOutcome.TransientFailure.class,
				client.recordPositiveInitialStock(tenantId, productId, actorId, new BigDecimal("5"), "key-202"));
		assertInstanceOf(ProvisionOutcome.TransientFailure.class,
				client.recordPositiveInitialStock(tenantId, productId, actorId, new BigDecimal("5"), "key-302"));
		assertInstanceOf(ProvisionOutcome.TransientFailure.class,
				client.recordPositiveInitialStock(tenantId, productId, actorId, new BigDecimal("5"), "key-400-no-definitive"));
		assertInstanceOf(ProvisionOutcome.TransientFailure.class,
				client.recordPositiveInitialStock(tenantId, productId, actorId, new BigDecimal("5"), "key-400-plain"));
		assertInstanceOf(ProvisionOutcome.TransientFailure.class,
				client.recordPositiveInitialStock(tenantId, productId, actorId, new BigDecimal("5"), "key-malformed-json"));
		assertInstanceOf(ProvisionOutcome.TransientFailure.class,
				client.recordPositiveInitialStock(tenantId, productId, actorId, new BigDecimal("5"), "key-wrong-tenant"));
		var serverErr = assertInstanceOf(ProvisionOutcome.TransientFailure.class,
				client.recordPositiveInitialStock(tenantId, productId, actorId, new BigDecimal("5"), "key-500-definitive-lie"));
		assertTrue(!serverErr.message().contains("SELECT"));

		// Explicit DEFINITIVE_BUSINESS_REJECTION -> DefinitiveFailure
		var definitive = assertInstanceOf(ProvisionOutcome.DefinitiveFailure.class,
				client.recordPositiveInitialStock(tenantId, productId, actorId, new BigDecimal("5"), "key-400-definitive"));
		assertEquals("INVALID_SCALE", definitive.errorCode());

		OperationReconcileOutcome lookupRes = client.lookupOperation(tenantId, InitialStockIntentType.POSITIVE_INITIAL_STOCK, "key-ok");
		var found = assertInstanceOf(OperationReconcileOutcome.FoundSucceeded.class, lookupRes);
		assertEquals(voucherId, found.voucherId());
		assertEquals("INITIAL_STOCK", found.operationType());
		assertTrue(Boolean.TRUE.equals(found.isInitialStock()));

		// D5-15A / D3-05: Missing operationType, missing voucherId (only resourceId), or missing isInitialStock must NOT be accepted
		server.createContext("/internal/inventory/operations/INITIAL_STOCK/key-missing-op", exchange -> {
			try (exchange) {
				byte[] bad = """
						{"status":"SUCCEEDED","voucherId":"%s","resourceId":"%s","tenantId":"%s","productId":"%s","isInitialStock":true}
						""".formatted(voucherId, voucherId, tenantId, productId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bad.length);
				exchange.getResponseBody().write(bad);
			}
		});
		server.createContext("/internal/inventory/operations/INITIAL_STOCK/key-resourceid-only", exchange -> {
			try (exchange) {
				byte[] bad = """
						{"operationType":"INITIAL_STOCK","status":"SUCCEEDED","resourceId":"%s","tenantId":"%s","productId":"%s","isInitialStock":true}
						""".formatted(voucherId, tenantId, productId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bad.length);
				exchange.getResponseBody().write(bad);
			}
		});
		assertInstanceOf(OperationReconcileOutcome.Unavailable.class,
				client.lookupOperation(tenantId, InitialStockIntentType.POSITIVE_INITIAL_STOCK, "key-missing-op"));
		assertInstanceOf(OperationReconcileOutcome.Unavailable.class,
				client.lookupOperation(tenantId, InitialStockIntentType.POSITIVE_INITIAL_STOCK, "key-resourceid-only"));

		// D5-15B / D3-09: Unknown upstream error message must NOT echo arbitrary upstream strings
		server.createContext("/internal/inventory/operations/INITIAL_STOCK/key-leaky-fail", exchange -> {
			try (exchange) {
				byte[] bad = """
						{"operationType":"INITIAL_STOCK","status":"FAILED","errorCode":"UNKNOWN_CODE","errorMessage":"org.postgresql.util.PSQLException detail at line 42"}
						""".getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bad.length);
				exchange.getResponseBody().write(bad);
			}
		});
		var leakyFail = assertInstanceOf(OperationReconcileOutcome.FoundFailed.class,
				client.lookupOperation(tenantId, InitialStockIntentType.POSITIVE_INITIAL_STOCK, "key-leaky-fail"));
		assertTrue(!leakyFail.message().contains("PSQLException"));
		assertTrue(!leakyFail.message().contains("line 42"));

		// D8-01: 409 PRODUCT_COUNT_IN_PROGRESS MUST map to TransientFailure (never DefinitiveFailure)
		var countLockOutcome = assertInstanceOf(ProvisionOutcome.TransientFailure.class,
				client.recordPositiveInitialStock(tenantId, productId, actorId, new BigDecimal("5"), "key-count-lock"));
		assertEquals("PRODUCT_COUNT_IN_PROGRESS", countLockOutcome.errorCode());
	}
}
