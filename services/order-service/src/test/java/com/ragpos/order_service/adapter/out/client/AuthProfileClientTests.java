package com.ragpos.order_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class AuthProfileClientTests {

    private final UUID userId = UUID.randomUUID();
    private final UUID tenantId = UUID.randomUUID();
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicReference<String> receivedAuth = new AtomicReference<>();
    private final AtomicReference<String> receivedCookie = new AtomicReference<>();
    private final AtomicReference<String> location = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();
    private HttpServer server;
    private AuthProfileClient client;

    @BeforeEach
    void setup() throws IOException {
        body.set("""
                {"userId":"%s","tenantId":"%s","permissions":["sales.order.create"],
                 "mustChangePassword":false,"mustSetupPin":false}
                """.formatted(userId, tenantId));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/auth/me", exchange -> {
            try (exchange) {
                receivedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                receivedCookie.set(exchange.getRequestHeaders().getFirst("Cookie"));
                if (location.get() != null) {
                    exchange.getResponseHeaders().set("Location", location.get());
                }
                byte[] response = body.get().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status.get(), response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        client = new AuthProfileClient("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void teardown() {
        server.stop(0);
    }

    @Test
    void normalizesBearerHeaderAndAuthenticatesWithCookie() {
        var bearerProfile = client.authenticate("bearer sample-token", null);
        assertEquals(userId, bearerProfile.userId());
        assertEquals(tenantId, bearerProfile.tenantId());
        assertTrue(bearerProfile.allows("sales.order.create"));
        assertEquals("Bearer sample-token", receivedAuth.get());
        assertNull(receivedCookie.get());

        var cookieProfile = client.authenticate(null, "other=1; ragpos_access_token=cookie-token; theme=dark");
        assertEquals(userId, cookieProfile.userId());
        assertNull(receivedAuth.get());
        assertEquals("ragpos_access_token=cookie-token", receivedCookie.get());
    }

    @Test
    void rejectsMissingInvalidHeadersAndRedirects() {
        var missing = assertThrows(ResponseStatusException.class, () -> client.authenticate(null, null));
        assertEquals(401, missing.getStatusCode().value());

        var unrelatedCookie = assertThrows(ResponseStatusException.class,
                () -> client.authenticate(null, "other=abc"));
        assertEquals(401, unrelatedCookie.getStatusCode().value());

        var crlf = assertThrows(ResponseStatusException.class,
                () -> client.authenticate("Bearer bad\r\ntoken", null));
        assertEquals(401, crlf.getStatusCode().value());

        status.set(302);
        location.set("http://127.0.0.1:" + server.getAddress().getPort() + "/elsewhere");
        var redirect = assertThrows(ResponseStatusException.class,
                () -> client.authenticate(null, "ragpos_access_token=cookie-token"));
        assertEquals(503, redirect.getStatusCode().value());
    }

    @Test
    void rejectsInactiveOnboardingSessions() {
        body.set("""
                {"userId":"%s","tenantId":"%s","permissions":["sales.order.create"],
                 "mustChangePassword":true,"mustSetupPin":false}
                """.formatted(userId, tenantId));
        var forbidden = assertThrows(ResponseStatusException.class,
                () -> client.authenticate(null, "ragpos_access_token=cookie-token"));
        assertEquals(403, forbidden.getStatusCode().value());
    }
}
