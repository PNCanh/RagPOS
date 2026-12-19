package com.ragpos.api_gateway;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewayEdgeSecurityTests {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final List<String> SPOOFED_HEADERS = List.of(
            "X-User-Id",
            "X-Tenant-Id",
            "X-User-Role",
            "X-User-Permissions",
            "X-Session-Id",
            "X-Gateway-Secret",
            "X-Internal-Secret",
            "X-Internal-Token",
            "X-Internal-Service-Credential",
            "X-Actor-User-Id",
            "X-Source-Service"
    );

    private static HttpServer upstream;
    private static final AtomicInteger upstreamHits = new AtomicInteger();

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void configureDownstream(DynamicPropertyRegistry registry) throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", exchange -> {
            upstreamHits.incrementAndGet();
            try (exchange) {
                Map<String, String> seen = new LinkedHashMap<>();
                for (String header : SPOOFED_HEADERS) {
                    String value = exchange.getRequestHeaders().getFirst(header);
                    if (value != null) {
                        seen.put(header, value);
                    }
                }
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                if (auth != null) {
                    seen.put("Authorization", auth);
                }
                String idemp = exchange.getRequestHeaders().getFirst("Idempotency-Key");
                if (idemp != null) {
                    seen.put("Idempotency-Key", idemp);
                }
                byte[] body = OBJECT_MAPPER.writeValueAsString(seen).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        upstream.start();
        String url = "http://127.0.0.1:" + upstream.getAddress().getPort();
        registry.add("ORDER_SERVICE_URL", () -> url);
        registry.add("AUTHENTICATION_SERVICE_URL", () -> url);
    }

    @AfterAll
    static void stopDownstream() {
        if (upstream != null) {
            upstream.stop(0);
        }
    }

    @BeforeEach
    void resetHits() {
        upstreamHits.set(0);
    }

    @Test
    void stripsSpoofedInternalHeadersAndPreservesClientHeaders() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/orders"))
                    .header("Authorization", "Bearer real-token")
                    .header("Idempotency-Key", "idem-123");
            for (String header : SPOOFED_HEADERS) {
                builder.header(header, "spoofed-" + header);
            }
            HttpResponse<String> response = client.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode());
            JsonNode json = OBJECT_MAPPER.readTree(response.body());
            for (String header : SPOOFED_HEADERS) {
                assertTrue(json.get(header) == null, "Expected stripped header: " + header);
            }
            assertEquals("Bearer real-token", json.get("Authorization").asText());
            assertEquals("idem-123", json.get("Idempotency-Key").asText());
        }
    }

    @Test
    void blocksInternalPathsIncludingMatrixParameterBypass() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            for (String path : List.of("/internal/events", "/internal/auth/verify-session", "/internal;x=1/events")) {
                HttpResponse<String> response = client.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                        HttpResponse.BodyHandlers.ofString()
                );
                assertEquals(404, response.statusCode(), path);
                JsonNode json = OBJECT_MAPPER.readTree(response.body());
                assertEquals("NOT_FOUND", json.get("code").asText(), path);
            }
            assertEquals(0, upstreamHits.get());
        }
    }

    @Test
    void csrfOriginGuardAndCorsEnforceAllowedOriginsForCookieMutations() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest evilOrigin = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/orders"))
                    .header("Cookie", "ragpos_access_token=dummy")
                    .header("Origin", "https://evil.example")
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> evilResp = client.send(evilOrigin, HttpResponse.BodyHandlers.ofString());
            assertEquals(403, evilResp.statusCode());
            assertEquals("CSRF_ORIGIN_REJECTED", OBJECT_MAPPER.readTree(evilResp.body()).get("code").asText());

            HttpRequest crossSite = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/orders"))
                    .header("Cookie", "ragpos_access_token=dummy")
                    .header("Sec-Fetch-Site", "cross-site")
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> crossResp = client.send(crossSite, HttpResponse.BodyHandlers.ofString());
            assertEquals(403, crossResp.statusCode());
            assertEquals("CSRF_ORIGIN_REJECTED", OBJECT_MAPPER.readTree(crossResp.body()).get("code").asText());
            assertEquals(0, upstreamHits.get());

            HttpRequest allowed = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/orders"))
                    .header("Cookie", "ragpos_access_token=dummy")
                    .header("Origin", "http://localhost:3000")
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<String> allowedResp = client.send(allowed, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, allowedResp.statusCode());
            assertEquals("http://localhost:3000", allowedResp.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
            assertEquals("true", allowedResp.headers().firstValue("Access-Control-Allow-Credentials").orElse(""));
        }
    }

    @Test
    void corsPreflightReturnsExpectedHeadersForAllowedOrigin() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest preflight = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/orders"))
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                    .header("Origin", "http://localhost:3000")
                    .header("Access-Control-Request-Method", "POST")
                    .build();
            HttpResponse<String> resp = client.send(preflight, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, resp.statusCode());
            assertEquals("http://localhost:3000", resp.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
            assertEquals("true", resp.headers().firstValue("Access-Control-Allow-Credentials").orElse(""));
            assertTrue(resp.headers().firstValue("Access-Control-Allow-Methods").orElse("").contains("POST"));
        }
    }
}
