package com.ragpos.inventory_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.ragpos.inventory_service.application.port.out.TenantApproverDirectory.ApproverAvailability;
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

class HttpTenantApproverDirectoryTest {

	private HttpServer server;
	private final Map<String, String> seen = new ConcurrentHashMap<>();
	private volatile int status = 200;
	private volatile String body = "";

	@BeforeEach
	void start() throws Exception {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			seen.put("path", exchange.getRequestURI().getPath());
			seen.put("query", exchange.getRequestURI().getQuery());
			seen.put("secret", String.valueOf(exchange.getRequestHeaders().getFirst("X-Internal-Secret")));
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

	private HttpTenantApproverDirectory directory() {
		return new HttpTenantApproverDirectory("http://127.0.0.1:" + server.getAddress().getPort(), "s3cret",
				Duration.ofMillis(500), Duration.ofMillis(1000));
	}

	@Test
	void asksAuthWithTheInternalSecretAndMapsTheAnswer() {
		UUID tenant = UUID.randomUUID();
		UUID owner = UUID.randomUUID();
		body = "{\"hasOtherApprover\":true}";

		assertInstanceOf(ApproverAvailability.Available.class, directory().checkOtherOwnerApprover(tenant, owner));
		assertEquals("/internal/auth/tenants/" + tenant + "/has-other-approver", seen.get("path"));
		assertEquals("permission=inventory.adjust.approve&excludeUserId=" + owner, seen.get("query"));
		assertEquals("s3cret", seen.get("secret"));

		body = "{\"hasOtherApprover\":false}";
		assertInstanceOf(ApproverAvailability.NoneFound.class, directory().checkOtherOwnerApprover(tenant, owner));
	}

	@Test
	void anAuthErrorKeepsTheCountButBlocksTheAdjustment() {
		status = 401;
		body = "{\"code\":\"INVALID_INTERNAL_SECRET\"}";
		assertInstanceOf(ApproverAvailability.Unavailable.class,
				directory().checkOtherOwnerApprover(UUID.randomUUID(), UUID.randomUUID()));
	}
}
