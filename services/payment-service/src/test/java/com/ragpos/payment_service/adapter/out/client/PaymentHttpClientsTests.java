package com.ragpos.payment_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.security.SecurityProperties;
import com.ragpos.payment_service.application.query.PaymentView;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PaymentHttpClientsTests {

    private HttpServer server;
    private final AtomicInteger status = new AtomicInteger(200);
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private InternalRestClientFactory clients;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            calls.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath()
                    + " token=" + exchange.getRequestHeaders().getFirst("X-Internal-Token")
                    + " tenant=" + exchange.getRequestHeaders().getFirst("X-Tenant-Id")
                    + " source=" + exchange.getRequestHeaders().getFirst("X-Source-Service")
                    + " body=" + body);
            exchange.sendResponseHeaders(status.get(), -1);
            exchange.close();
        });
        server.start();
        var properties = new SecurityProperties();
        properties.setInternalSecret("shared-secret");
        clients = new InternalRestClientFactory(properties, "payment-service", Duration.ofSeconds(1), Duration.ofSeconds(2));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void guaranteeMapsInventoryAnswers() {
        var client = new InventoryGuaranteeClient(clients, url());
        UUID tenant = UUID.randomUUID(), order = UUID.randomUUID(), reservation = UUID.randomUUID(), op = UUID.randomUUID();
        assertTrue(client.guarantee(tenant, order, reservation, op));
        String call = calls.getFirst();
        assertTrue(call.startsWith("POST /internal/inventory/reservations/" + reservation + "/guarantee"), call);
        assertTrue(call.contains("token=shared-secret") && call.contains("tenant=" + tenant)
                && call.contains("source=payment-service"), call);
        assertTrue(call.contains("\"orderId\":\"" + order + "\"") && call.contains("\"operationId\":\"" + op + "\""), call);
        status.set(409);
        assertFalse(client.guarantee(tenant, order, reservation, op));
        status.set(500);
        assertThrows(IllegalStateException.class, () -> client.guarantee(tenant, order, reservation, op));
    }

    @Test
    void notifierPostsPaymentResultAndToleratesFailures() {
        PaymentView payment = new PaymentView(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "QR", "SUCCEEDED",
                new BigDecimal("45000.00"), "VND", null, "MOCK_VIETQR", "MQR-1", "qr", Instant.now(),
                Instant.parse("2026-12-16T01:02:03Z"), Instant.now());
        new OrderPaymentNotifier(clients, url()).paymentResult(payment);
        String call = calls.getFirst();
        assertTrue(call.startsWith("POST /internal/orders/" + payment.orderId() + "/payment-result"), call);
        assertTrue(call.contains("tenant=" + payment.tenantId()) && call.contains("token=shared-secret"), call);
        assertTrue(call.contains("\"paymentId\":\"" + payment.paymentId() + "\"")
                && call.contains("\"status\":\"SUCCEEDED\"") && call.contains("\"paidAt\":\"2026-12-16T01:02:03Z\""), call);
        status.set(500);
        assertDoesNotThrow(() -> new OrderPaymentNotifier(clients, url()).paymentResult(payment));
        assertDoesNotThrow(() -> new OrderPaymentNotifier(clients, "http://127.0.0.1:1").paymentResult(payment));
        assertDoesNotThrow(() -> new OrderPaymentNotifier(clients, "").paymentResult(payment));
    }
}
