package com.ragpos.order_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.ragpos.order_service.application.command.ManageOrderLifecycle.Conflict;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Unavailable;
import com.ragpos.order_service.application.command.VerifyAndCloseUnpaid.Outcome;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

class PaymentHttpClientTests {

    @Test
    void sendsAuthenticatedCashContractAndDistinguishesRefusalFromUnknownResults() throws IOException {
        UUID tenant = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID reservation = UUID.randomUUID();
        UUID operation = UUID.randomUUID();
        UUID payment = UUID.randomUUID();
        String token = UUID.randomUUID().toString().replace("-", "");
        var status = new AtomicInteger(200);
        var reply = new AtomicReference<>("""
                {"paymentId":"%s","paidAt":"2026-12-15T08:00:00Z"}
                """.formatted(payment));
        var body = new AtomicReference<String>();
        var requestLine = new AtomicReference<String>();
        var authorization = new AtomicReference<String>();
        var location = new AtomicReference<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/payments/", exchange -> {
            try (exchange) {
                requestLine.set(exchange.getRequestMethod() + " " + exchange.getRequestURI());
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                if (location.get() != null) {
                    exchange.getResponseHeaders().set("Location", location.get());
                }
                byte[] response = reply.get().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status.get(), response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var client = new PaymentHttpClient("http://127.0.0.1:" + server.getAddress().getPort(), token);
            var amount = new BigDecimal("45000");
            var received = new BigDecimal("50000");
            var paid = client.collectCash(tenant, order, actor, reservation, operation, amount, "VND", received, "CASH")
                    .orElseThrow();
            assertEquals(payment, paid.paymentId());
            assertEquals(Instant.parse("2026-12-15T08:00:00Z"), paid.paidAt());
            assertEquals("Bearer " + token, authorization.get());
            assertTrue(body.get().contains("\"actorId\":\"" + actor + "\""));
            assertTrue(body.get().contains("\"operationId\":\"" + operation + "\""));
            assertTrue(body.get().contains("\"cashReceived\":50000"));
            status.set(409);
            reply.set("{\"code\":\"CASH_REFUSED\"}");
            assertTrue(client.collectCash(tenant, order, actor, reservation, operation, amount, "VND", received, "CASH")
                    .isEmpty());
            reply.set("{\"code\":\"ALREADY_PAID\"}");
            assertThrows(Conflict.class,
                    () -> client.collectCash(tenant, order, actor, reservation, operation, amount, "VND", received, "CASH"));
            reply.set("{\"code\":\"PAYMENT_PENDING\"}");
            assertThrows(Conflict.class,
                    () -> client.collectCash(tenant, order, actor, reservation, operation, amount, "VND", received, "CASH"));
            status.set(404);
            assertThrows(Unavailable.class, () -> client.lookupCash(tenant, order, operation));
            assertEquals("GET /internal/payments/cash/" + tenant + "/" + order + "/" + operation, requestLine.get());
            assertEquals("Bearer " + token, authorization.get());
            status.set(302);
            location.set("http://127.0.0.1:" + server.getAddress().getPort() + "/redirected");
            assertThrows(Unavailable.class,
                    () -> client.collectCash(tenant, order, actor, reservation, operation, amount, "VND", received, "CASH"));
            location.set(null);
            status.set(200);
            reply.set("{\"outcome\":\"CLOSED_UNPAID\"}");
            assertEquals(Outcome.CLOSED_UNPAID, client.verifyAndCloseUnpaid(tenant, order).outcome());
            assertEquals("POST /internal/payments/verify-and-close-unpaid", requestLine.get());
            assertTrue(body.get().contains("\"orderId\":\"" + order + "\""));
            assertEquals("Bearer " + token, authorization.get());
            reply.set("{\"outcome\":\"PAID\"}");
            assertThrows(Unavailable.class, () -> client.verifyAndCloseUnpaid(tenant, order));
        } finally {
            server.stop(0);
        }
    }
}
