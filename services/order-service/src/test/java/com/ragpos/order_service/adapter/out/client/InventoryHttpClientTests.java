package com.ragpos.order_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.ragpos.order_service.application.command.ManageOrderLifecycle.Conflict;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.PriceChanged;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.StockItem;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Unavailable;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class InventoryHttpClientTests {

    private static final String BASE = "/internal/inventory/reservations";
    private final UUID tenant = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final UUID product = UUID.randomUUID();
    private final UUID item = UUID.randomUUID();
    private final UUID operation = UUID.randomUUID();
    private final UUID reservation = UUID.randomUUID();
    private final UUID payment = UUID.randomUUID();
    private final UUID stockOperation = UUID.randomUUID();
    private final UUID saleTransaction = UUID.randomUUID();
    private final Instant paidAt = Instant.parse("2026-12-18T09:01:00Z");
    private final JsonMapper json = JsonMapper.builder().build();
    private final List<StockItem> items = List.of(new StockItem(item, product, new BigDecimal("2.000"),
            "chai", 0, new BigDecimal("25000"), 3L));

    private InventoryHttpClient client(StubServer server) {
        return new InventoryHttpClient(new InternalServiceClient(server.url(), "inventory-test-credential"),
                (t, o, r, op) -> {
                    assertEquals(List.of(tenant, order, reservation, operation), List.of(t, o, r, op));
                    return new InventoryHttpClient.Issue(t, o, op, payment, paidAt,
                            List.of(new InventoryHttpClient.IssueLine(item, product, new BigDecimal("2.000"))));
                });
    }

    @Test
    void reserveSendsDedicatedCredentialAndAllPriceEvidence() throws Exception {
        try (var server = new StubServer()) {
            server.respond(200, view(reservation, "ACTIVE", "VERIFIED", Instant.now().plusSeconds(60)));
            assertEquals(reservation, client(server).reserve(tenant, order, operation, items).orElseThrow());
            var call = server.last();
            assertEquals("POST " + BASE, call.method() + " " + call.uri());
            assertEquals("inventory-test-credential", call.headers().getFirst("X-Internal-Service-Credential"));
            assertNull(call.headers().getFirst("X-Internal-Token"));
            assertEquals(tenant.toString(), call.headers().getFirst("X-Tenant-Id"));
            var body = json.readTree(call.body());
            assertEquals(tenant.toString(), body.path("tenantId").asText());
            assertEquals(order.toString(), body.path("orderId").asText());
            assertEquals(operation.toString(), body.path("operationId").asText());
            var line = body.path("items").get(0);
            assertEquals(item.toString(), line.path("orderItemId").asText());
            assertEquals(product.toString(), line.path("productId").asText());
            assertEquals("chai", line.path("unitCode").asText());
            assertEquals(0, line.path("quantityScale").asInt());
            assertEquals(25000, line.path("expectedUnitPrice").asInt());
            assertEquals(3, line.path("expectedProductVersion").asInt());
        }
    }

    @Test
    void reserveDistinguishesPriceChangesDefinitiveRefusalsAndUnverifiedReservations() throws Exception {
        try (var server = new StubServer()) {
            var client = client(server);
            server.respond(409, """
                    {"code":"PRICE_CHANGED_BEFORE_RESERVE","lineErrors":[{"lineIndex":0,
                       "orderItemId":"%s","productId":"%s","currentSellingPrice":26000,"currentProductStatus":"ACTIVE"}]}
                    """.formatted(item, product));
            var changed = assertThrows(PriceChanged.class, () -> client.reserve(tenant, order, operation, items));
            assertEquals(new BigDecimal("26000"), changed.lines().getFirst().currentSellingPrice());
            assertEquals(item, changed.lines().getFirst().orderItemId());
            server.respond(409, "{\"code\":\"INSUFFICIENT_STOCK\"}");
            assertTrue(client.reserve(tenant, order, operation, items).isEmpty());
            server.respond(409, """
                    {"errorCode":"COUNT_LOCKED","lineErrors":[{"code":"PRODUCT_COUNT_IN_PROGRESS","productId":"%s"}]}
                    """.formatted(product));
            var locked = assertThrows(com.ragpos.order_service.application.command.ManageOrderLifecycle.Conflict.class,
                    () -> client.reserve(tenant, order, operation, items));
            assertTrue(locked.getMessage().contains("kiểm kê"));
            server.respond(409, """
                    {"code":"RESERVATION_REJECTED","lineErrors":[{"code":"PRODUCT_COUNT_IN_PROGRESS","productId":"%s"}]}
                    """.formatted(product));
            var refusal = assertThrows(com.ragpos.order_service.application.command.ManageOrderLifecycle.CountLocked.class,
                    () -> client.reserve(tenant, order, operation, items));
            assertEquals(product, refusal.lines().getFirst().productId());
            server.respond(503, "{}");
            assertThrows(Unavailable.class, () -> client.reserve(tenant, order, operation, items));
            server.respond(200, view(reservation, "ACTIVE", "PENDING_POST_CHECK", Instant.now().plusSeconds(60)));
            assertThrows(Unavailable.class, () -> client.reserve(tenant, order, operation, items));
        }
    }

    @Test
    void cashPreflightRequiresTheCurrentVerifiedActiveUnexpiredReservation() throws Exception {
        try (var server = new StubServer()) {
            var client = client(server);
            server.respond(200, view(reservation, "ACTIVE", "VERIFIED", Instant.now().plusSeconds(60)));
            client.requirePayable(tenant, order, reservation);
            assertEquals(BASE + "/by-order/" + order + "?tenantId=" + tenant, server.last().uri());
            server.respond(200, view(reservation, "ACTIVE", "VERIFIED", Instant.now().minusSeconds(1)));
            assertThrows(Conflict.class, () -> client.requirePayable(tenant, order, reservation));
            server.respond(200, view(reservation, "ACTIVE", "PENDING_POST_CHECK", Instant.now().plusSeconds(60)));
            assertThrows(Conflict.class, () -> client.requirePayable(tenant, order, reservation));
            server.respond(200, view(UUID.randomUUID(), "ACTIVE", "VERIFIED", Instant.now().plusSeconds(60)));
            assertThrows(Conflict.class, () -> client.requirePayable(tenant, order, reservation));
        }
    }

    @Test
    void releaseUsesStableClosedPaymentEvidenceAndHandlesDelayedRelease() throws Exception {
        try (var server = new StubServer()) {
            var client = client(server);
            server.respond(409, "{\"code\":\"PAYMENT_UNRESOLVED\"}");
            assertThrows(Conflict.class, () -> client.release(tenant, order, reservation));
            var call = server.last();
            assertEquals("POST " + BASE + "/" + reservation + "/release", call.method() + " " + call.uri());
            var body = json.readTree(call.body());
            assertEquals("close-unpaid:" + reservation, body.path("requestKey").asText());
            assertEquals(order.toString(), body.path("orderId").asText());
            assertTrue(body.path("paymentClosedVerified").asBoolean());
            assertEquals("OTHER", body.path("reasonCode").asText());
            server.respond(200, view(reservation, "RELEASED", "VERIFIED", paidAt));
            client.release(tenant, order, reservation);
            assertEquals(call.body(), server.last().body());
            server.router = request -> request.method().equals("POST") ? new StubServer.Reply(503, "{}")
                    : new StubServer.Reply(200, view(reservation, "RELEASED", "VERIFIED", paidAt));
            client.release(tenant, order, reservation);
            assertEquals("GET", server.last().method());
            server.router = request -> request.method().equals("POST") ? new StubServer.Reply(503, "{}")
                    : new StubServer.Reply(200, view(UUID.randomUUID(), "RELEASED", "VERIFIED", paidAt));
            assertThrows(Unavailable.class, () -> client.release(tenant, order, reservation));
        }
    }

    @Test
    void issueReusesPaymentProofAndRecoversOnlyTheMatchingReservationLedger() throws Exception {
        try (var server = new StubServer()) {
            var client = client(server);
            server.router = call -> "POST".equals(call.method()) ? new StubServer.Reply(503, "{}")
                    : new StubServer.Reply(200, committed(reservation));
            assertEquals(stockOperation, client.issue(tenant, order, reservation, operation));
            var initial = server.calls.getFirst();
            assertEquals(BASE + "/" + reservation + "/issue", initial.uri());
            var body = json.readTree(initial.body());
            assertEquals(operation.toString(), body.path("operationId").asText());
            assertEquals(payment.toString(), body.path("paymentId").asText());
            assertEquals(paidAt.toString(), body.path("paidAt").asText());
            assertEquals(item.toString(), body.path("items").get(0).path("orderItemId").asText());
            server.router = call -> "POST".equals(call.method()) ? new StubServer.Reply(503, "{}")
                    : new StubServer.Reply(200, committed(UUID.randomUUID()));
            assertThrows(Unavailable.class, () -> client.issue(tenant, order, reservation, operation));
            assertEquals(initial.body(), server.calls.get(2).body());
            server.router = null;
            server.respond(200, committed(reservation));
            assertEquals(stockOperation, client.issue(tenant, order, reservation, operation));
            assertEquals(initial.body(), server.last().body());
        }
    }

    @Test
    void raisesLatePaymentAlertWhenInventoryHasReleasedThePaidReservation() throws Exception {
        try (var server = new StubServer()) {
            server.router = call -> {
                if (call.uri().endsWith("/late-payment-alert")) {
                    return new StubServer.Reply(202, "{}");
                }
                return "POST".equals(call.method()) ? new StubServer.Reply(409, "{}")
                        : new StubServer.Reply(200, view(reservation, "EXPIRED", "VERIFIED", paidAt));
            };
            assertThrows(Conflict.class, () -> client(server).issue(tenant, order, reservation, operation));
            var alert = server.last();
            assertEquals(BASE + "/" + reservation + "/late-payment-alert", alert.uri());
            assertEquals(payment.toString(), json.readTree(alert.body()).path("paymentId").asText());
        }
    }

    private String view(UUID id, String status, String verification, Instant expiresAt) {
        return """
                {"reservationId":"%s","orderId":"%s","status":"%s","priceVerificationStatus":"%s","expiresAt":"%s"}
                """.formatted(id, order, status, verification, expiresAt);
    }

    private String committed(UUID id) {
        return """
                {"reservationId":"%s","orderId":"%s","status":"COMMITTED","stockOperationId":"%s",
                 "items":[{"orderItemId":"%s","productId":"%s","quantity":2}],
                 "lineTransactions":[{"orderItemId":"%s","productId":"%s","saleTransactionId":"%s"}]}
                """.formatted(id, order, stockOperation, item, product, item, product, saleTransaction);
    }
}
