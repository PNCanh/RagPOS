package com.ragpos.inventory_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ragpos.inventory_service.adapter.in.web.CredentialMapServiceCallerVerifier;
import com.ragpos.inventory_service.domain.model.InventoryException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class HttpProductCatalogClientTest {

	private HttpServer server;

	@AfterEach
	void tearDown() {
		if (server != null) {
			server.stop(0);
		}
	}

	@Test
	void queriesInternalProductEndpointsWithServiceCredentialAndFailsSafelyOnErrors() throws IOException {
		UUID tenantId = UUID.randomUUID();
		UUID productId = UUID.randomUUID();
		UUID missingId = UUID.randomUUID();
		AtomicReference<String> receivedToken = new AtomicReference<>();

		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/internal/products/" + productId, exchange -> {
			try (exchange) {
				receivedToken.set(exchange.getRequestHeaders().getFirst(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER));
				byte[] json = """
						{"productId":"%s","tenantId":"%s","sku":"SP000001","barcode":"0012","productName":"Nước suối","unitCode":"chai","quantityScale":0,"sellingPrice":10000,"currency":"VND","status":"ACTIVE"}
						""".formatted(productId, tenantId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, json.length);
				exchange.getResponseBody().write(json);
			}
		});
		server.createContext("/internal/products/" + missingId, exchange -> {
			try (exchange) {
				exchange.sendResponseHeaders(404, -1);
			}
		});
		server.createContext("/internal/products/batch-lookup", exchange -> {
			try (exchange) {
				byte[] json = """
						{"%s":{"productId":"%s","tenantId":"%s","sku":"SP000001","barcode":"0012","productName":"Nước suối","unitCode":"chai","quantityScale":0,"sellingPrice":10000,"currency":"VND","status":"ACTIVE"}}
						""".formatted(productId, productId, tenantId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, json.length);
				exchange.getResponseBody().write(json);
			}
		});
		server.createContext("/internal/products/lookup", exchange -> {
			try (exchange) {
				String query = exchange.getRequestURI().getQuery();
				if (query != null && query.contains("q=outage")) {
					exchange.sendResponseHeaders(500, -1);
					return;
				}
				byte[] json = """
						[{"productId":"%s","tenantId":"%s","sku":"SP000001","barcode":"0012","productName":"Nước suối","unitCode":"chai","quantityScale":0,"sellingPrice":10000,"currency":"VND","status":"DISCONTINUED"}]
						""".formatted(productId, tenantId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, json.length);
				exchange.getResponseBody().write(json);
			}
		});
		server.createContext("/internal/products/catalog", exchange -> {
			try (exchange) {
				String query = exchange.getRequestURI().getQuery();
				UUID extraId = UUID.randomUUID();
				if (query != null && query.contains("afterProductId=")) {
					byte[] page2 = """
							{"items":[{"productId":"%s","tenantId":"%s","sku":"SP000002","barcode":"0013","productName":"Trà xanh","unitCode":"chai","quantityScale":0,"sellingPrice":12000,"currency":"VND","status":"ACTIVE"}],"nextAfterProductId":null,"hasMore":false}
							""".formatted(extraId, tenantId).getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(200, page2.length);
					exchange.getResponseBody().write(page2);
					return;
				}
				byte[] page1 = """
						{"items":[{"productId":"%s","tenantId":"%s","sku":"SP000001","barcode":"0012","productName":"Nước suối","unitCode":"chai","quantityScale":0,"sellingPrice":10000,"currency":"VND","status":"DISCONTINUED"}],"nextAfterProductId":"%s","hasMore":true}
						""".formatted(productId, tenantId, productId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, page1.length);
				exchange.getResponseBody().write(page1);
			}
		});
		UUID wrongIdProd = UUID.randomUUID();
		server.createContext("/internal/products/" + wrongIdProd, exchange -> {
			try (exchange) {
				byte[] mismatch = """
						{"productId":"%s","tenantId":"%s","sku":"SP99","productName":"Sai ID","unitCode":"chai","quantityScale":0,"sellingPrice":10000,"currency":"VND","status":"ACTIVE"}
						""".formatted(UUID.randomUUID(), tenantId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, mismatch.length);
				exchange.getResponseBody().write(mismatch);
			}
		});
		server.start();

		HttpProductCatalogClient client = new HttpProductCatalogClient(
				"http://127.0.0.1:" + server.getAddress().getPort(),
				"inv-svc-secret",
				Duration.ofSeconds(1),
				Duration.ofSeconds(1));

		var found = client.getById(tenantId, productId).orElseThrow();
		assertEquals("SP000001", found.sku());
		assertEquals(0, found.quantityScale());
		assertEquals("inv-svc-secret", receivedToken.get());

		assertTrue(client.getById(tenantId, missingId).isEmpty());
		assertEquals(1, client.findByIds(tenantId, List.of(productId)).size());

		var byBarcode = client.findByBarcode(tenantId, "0012", true).orElseThrow();
		assertTrue(byBarcode.isDiscontinued());

		InventoryException outage = assertThrows(InventoryException.class,
				() -> client.searchForInventory(tenantId, "outage", true, 20));
		assertEquals(HttpStatus.SERVICE_UNAVAILABLE, outage.status());
		assertEquals("PRODUCT_SERVICE_UNAVAILABLE", outage.code());

		// D4-02: searchAllForInventory iterates keyset pages completely
		var fullCatalog = client.searchAllForInventory(tenantId, null, true);
		assertEquals(2, fullCatalog.size());

		// D4-11: Wrong productId returned by Product Service is rejected cleanly
		InventoryException identityErr = assertThrows(InventoryException.class,
				() -> client.getById(tenantId, wrongIdProd));
		assertEquals("PRODUCT_SERVICE_INVALID_RESPONSE", identityErr.code());

		// D5-15C (D4-11): Reject invalid unitCode / mismatched (unitCode, quantityScale) pairs
		UUID badScaleProd = UUID.randomUUID();
		UUID unknownUnitProd = UUID.randomUUID();
		server.createContext("/internal/products/" + badScaleProd, exchange -> {
			try (exchange) {
				byte[] bad = """
						{"productId":"%s","tenantId":"%s","sku":"SP98","productName":"Gạo","unitCode":"kg","quantityScale":1,"sellingPrice":20000,"currency":"VND","status":"ACTIVE"}
						""".formatted(badScaleProd, tenantId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bad.length);
				exchange.getResponseBody().write(bad);
			}
		});
		server.createContext("/internal/products/" + unknownUnitProd, exchange -> {
			try (exchange) {
				byte[] bad = """
						{"productId":"%s","tenantId":"%s","sku":"SP97","productName":"X","unitCode":"unknown","quantityScale":0,"sellingPrice":10000,"currency":"VND","status":"ACTIVE"}
						""".formatted(unknownUnitProd, tenantId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bad.length);
				exchange.getResponseBody().write(bad);
			}
		});
		assertEquals("PRODUCT_SERVICE_INVALID_RESPONSE",
				assertThrows(InventoryException.class, () -> client.getById(tenantId, badScaleProd)).code());
		assertEquals("PRODUCT_SERVICE_INVALID_RESPONSE",
				assertThrows(InventoryException.class, () -> client.getById(tenantId, unknownUnitProd)).code());

		// D6-09: Reject missing tenantId, cross-tenant tenantId, missing quantityScale (even for int unit), and batch mismatches
		UUID noTenantProd = UUID.randomUUID();
		UUID otherTenantProd = UUID.randomUUID();
		UUID missingScaleChaiProd = UUID.randomUUID();
		UUID missingScaleKgProd = UUID.randomUUID();
		UUID batchMismatchId = UUID.randomUUID();

		server.createContext("/internal/products/" + noTenantProd, exchange -> {
			try (exchange) {
				byte[] json = """
						{"productId":"%s","sku":"SP96","productName":"Thiếu tenant","unitCode":"chai","quantityScale":0,"sellingPrice":10000,"currency":"VND","status":"ACTIVE"}
						""".formatted(noTenantProd).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, json.length);
				exchange.getResponseBody().write(json);
			}
		});
		server.createContext("/internal/products/" + otherTenantProd, exchange -> {
			try (exchange) {
				byte[] json = """
						{"productId":"%s","tenantId":"%s","sku":"SP95","productName":"Khác hộ","unitCode":"chai","quantityScale":0,"sellingPrice":10000,"currency":"VND","status":"ACTIVE"}
						""".formatted(otherTenantProd, UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, json.length);
				exchange.getResponseBody().write(json);
			}
		});
		server.createContext("/internal/products/" + missingScaleChaiProd, exchange -> {
			try (exchange) {
				byte[] json = """
						{"productId":"%s","tenantId":"%s","sku":"SP94","productName":"Thiếu scale chai","unitCode":"chai","sellingPrice":10000,"currency":"VND","status":"ACTIVE"}
						""".formatted(missingScaleChaiProd, tenantId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, json.length);
				exchange.getResponseBody().write(json);
			}
		});
		server.createContext("/internal/products/" + missingScaleKgProd, exchange -> {
			try (exchange) {
				byte[] json = """
						{"productId":"%s","tenantId":"%s","sku":"SP93","productName":"Thiếu scale kg","unitCode":"kg","sellingPrice":20000,"currency":"VND","status":"ACTIVE"}
						""".formatted(missingScaleKgProd, tenantId).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, json.length);
				exchange.getResponseBody().write(json);
			}
		});

		assertEquals("PRODUCT_SERVICE_INVALID_RESPONSE",
				assertThrows(InventoryException.class, () -> client.getById(tenantId, noTenantProd)).code());
		assertEquals("PRODUCT_SERVICE_INVALID_RESPONSE",
				assertThrows(InventoryException.class, () -> client.getById(tenantId, otherTenantProd)).code());
		assertEquals("PRODUCT_SERVICE_INVALID_RESPONSE",
				assertThrows(InventoryException.class, () -> client.getById(tenantId, missingScaleChaiProd)).code());
		assertEquals("PRODUCT_SERVICE_INVALID_RESPONSE",
				assertThrows(InventoryException.class, () -> client.getById(tenantId, missingScaleKgProd)).code());

		// Also reject findByIds when returned map contains wrong productId or unrequested key
		HttpServer badBatchServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		try {
			badBatchServer.createContext("/internal/products/batch-lookup", exchange -> {
				try (exchange) {
					byte[] json = """
							{"%s":{"productId":"%s","tenantId":"%s","sku":"SP92","productName":"Wrong inner ID","unitCode":"chai","quantityScale":0,"sellingPrice":10000,"currency":"VND","status":"ACTIVE"}}
							""".formatted(batchMismatchId, UUID.randomUUID(), tenantId).getBytes(StandardCharsets.UTF_8);
					exchange.getResponseHeaders().set("Content-Type", "application/json");
					exchange.sendResponseHeaders(200, json.length);
					exchange.getResponseBody().write(json);
				}
			});
			badBatchServer.start();
			HttpProductCatalogClient badBatchClient = new HttpProductCatalogClient(
					"http://127.0.0.1:" + badBatchServer.getAddress().getPort(),
					"inv-svc-secret",
					Duration.ofSeconds(1),
					Duration.ofSeconds(1));
			assertEquals("PRODUCT_SERVICE_INVALID_RESPONSE",
					assertThrows(InventoryException.class,
							() -> badBatchClient.findByIds(tenantId, List.of(batchMismatchId))).code());
		} finally {
			badBatchServer.stop(0);
		}
	}
}
