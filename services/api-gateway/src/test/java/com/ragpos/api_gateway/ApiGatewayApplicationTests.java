package com.ragpos.api_gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.nio.charset.StandardCharsets;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiGatewayApplicationTests {

	private static HttpServer upstream;

	@LocalServerPort
	int port;

	@DynamicPropertySource
	static void configureDownstream(DynamicPropertyRegistry registry) throws IOException {
		upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		upstream.createContext("/", exchange -> {
			try (exchange) {
				String response = String.join("|", exchange.getRequestMethod(), exchange.getRequestURI().toString(),
						String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")),
						String.valueOf(exchange.getRequestHeaders().getFirst("Idempotency-Key")));
				byte[] body = response.getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
		});
		upstream.start();
		for (String service : List.of("ORDER", "CUSTOMER", "PRODUCT", "PAYMENT", "REPORT")) {
			registry.add(service + "_SERVICE_URL", () -> "http://127.0.0.1:" + upstream.getAddress().getPort());
		}
	}

	@AfterAll
	static void stopDownstream() {
		if (upstream != null) {
			upstream.stop(0);
		}
	}

	@Test
	void forwardsPublicPathsAndKeepsInternalPathsPrivate() throws Exception {
		try (HttpClient client = HttpClient.newHttpClient()) {
			for (String resource : List.of("customers", "products", "categories", "payments", "returns", "reports")) {
				for (String suffix : List.of("", "/123")) {
					String path = "/api/" + resource + suffix;
					var response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
							HttpResponse.BodyHandlers.ofString());
					assertEquals(200, response.statusCode(), path);
					assertEquals("GET|" + path + "|null|null", response.body());
				}
			}
			var docs = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api-docs/customer-service")).build(),
					HttpResponse.BodyHandlers.ofString());
			assertEquals("GET|/v3/api-docs|null|null", docs.body());
			var internal = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/internal/events")).build(),
					HttpResponse.BodyHandlers.ofString());
			assertEquals(404, internal.statusCode());
		}
	}

	@Test
	void forwardsOrderPathsQueryAndHeaders() throws Exception {
		try (HttpClient client = HttpClient.newHttpClient()) {
			var list = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/orders?page=1"))
					.header("Authorization", "Bearer test").GET().build();
			var response = client.send(list, HttpResponse.BodyHandlers.ofString());
			assertEquals(200, response.statusCode());
			assertEquals("GET|/api/orders?page=1|Bearer test|null", response.body());

			String path = "/api/orders/22b8bb18-58a5-47a8-89b3-315ea11ea430/payments/cash";
			var checkout = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
					.header("Authorization", "Bearer test").header("Idempotency-Key", "demo-key")
					.POST(HttpRequest.BodyPublishers.noBody()).build();
			response = client.send(checkout, HttpResponse.BodyHandlers.ofString());
			assertEquals(200, response.statusCode());
			assertEquals("POST|" + path + "|Bearer test|demo-key", response.body());
		}
	}

}
