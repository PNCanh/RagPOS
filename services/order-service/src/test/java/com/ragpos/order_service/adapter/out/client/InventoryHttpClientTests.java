package com.ragpos.order_service.adapter.out.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.security.SecurityProperties;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Conflict;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.StockItem;
import com.ragpos.order_service.application.command.ManageOrderLifecycle.Unavailable;
import org.junit.jupiter.api.Test;

class InventoryHttpClientTests {

    private final UUID tenant = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final UUID product = UUID.randomUUID();
    private final UUID item = UUID.randomUUID();
    private final UUID operation = UUID.randomUUID();

    private InventoryHttpClient client(StubServer server) {
        SecurityProperties security = new SecurityProperties();
        security.setInternalSecret("shared-secret");
        var factory = new InternalRestClientFactory(security, "order-service",
                Duration.ofSeconds(1), Duration.ofSeconds(2));
        return new InventoryHttpClient(factory.forBaseUrl(server.url()), (t, o) -> Map.of(product, item));
    }

    @Test
    void reserveSendsSecretTenantIdempotencyKeyAndResolvedOrderItemId() throws Exception {
        try (var server = new StubServer()) {
            UUID reservation = UUID.randomUUID();
            server.respond(201, "{\"reservationId\":\"%s\",\"status\":\"ACTIVE\",\"extra\":1}".formatted(reservation));
            var result = client(server).reserve(tenant, order, operation,
                    List.of(new StockItem(product, new BigDecimal("2.000"))));

            assertEquals(reservation, result.orElseThrow());
            var call = server.last();
            assertEquals("POST /internal/inventory/reservations", call.method() + " " + call.uri());
            assertEquals("shared-secret", call.headers().getFirst("X-Internal-Token"));
            assertEquals("order-service", call.headers().getFirst("X-Source-Service"));
            assertEquals(tenant.toString(), call.headers().getFirst("X-Tenant-Id"));
            assertEquals(operation.toString(), call.headers().getFirst("Idempotency-Key"));
            assertTrue(call.body().contains("\"orderItemId\":\"" + item + "\""), call.body());
            assertTrue(call.body().contains("\"orderId\":\"" + order + "\""), call.body());
        }
    }

    @Test
    void reserveDistinguishesDefinitiveRefusalFromUnknownOutcome() throws Exception {
        try (var server = new StubServer()) {
            var items = List.of(new StockItem(product, BigDecimal.ONE));
            server.respond(409, "{\"status\":409,\"errorCode\":\"INSUFFICIENT_STOCK\",\"message\":\"x\"}");
            assertTrue(client(server).reserve(tenant, order, operation, items).isEmpty());
            server.respond(409, "{\"errorCode\":\"COUNT_LOCKED\"}");
            assertTrue(client(server).reserve(tenant, order, operation, items).isEmpty());
            server.respond(409, "{\"errorCode\":\"IDEMPOTENCY_KEY_REUSED\"}");
            assertThrows(Unavailable.class, () -> client(server).reserve(tenant, order, operation, items));
            server.respond(503, "{}");
            assertThrows(Unavailable.class, () -> client(server).reserve(tenant, order, operation, items));
            server.respond(201, "{}");
            assertThrows(Unavailable.class, () -> client(server).reserve(tenant, order, operation, items));
        }
        var closed = new StubServer();
        var unreachable = client(closed);
        closed.close();
        assertThrows(Unavailable.class, () -> unreachable.reserve(tenant, order, operation,
                List.of(new StockItem(product, BigDecimal.ONE))));
    }

    @Test
    void reserveFailsWhenTheOrderHasNoItemForTheProduct() throws Exception {
        try (var server = new StubServer()) {
            assertThrows(Unavailable.class, () -> client(server).reserve(tenant, order, operation,
                    List.of(new StockItem(UUID.randomUUID(), BigDecimal.ONE))));
            assertTrue(server.calls.isEmpty());
        }
    }

    @Test
    void releaseAndIssueFollowTheReservationContract() throws Exception {
        try (var server = new StubServer()) {
            UUID reservation = UUID.randomUUID();
            UUID stockOperation = UUID.randomUUID();
            server.respond(200, "{\"reservationId\":\"%s\",\"status\":\"RELEASED\"}".formatted(reservation));
            client(server).release(tenant, order, reservation);
            assertEquals("POST /internal/inventory/reservations/" + reservation + "/release",
                    server.last().method() + " " + server.last().uri());

            server.respond(409, "{\"errorCode\":\"RESERVATION_COMMITTED\"}");
            assertThrows(Conflict.class, () -> client(server).release(tenant, order, reservation));
            server.respond(500, "{}");
            assertThrows(Unavailable.class, () -> client(server).release(tenant, order, reservation));

            server.respond(200, "{\"stockOperationId\":\"%s\",\"lines\":[]}".formatted(stockOperation));
            assertEquals(stockOperation, client(server).issue(tenant, order, reservation, operation));
            assertEquals("POST /internal/inventory/reservations/" + reservation + "/commit",
                    server.last().method() + " " + server.last().uri());
            assertTrue(server.last().body().contains(order.toString()));

            server.respond(409, "{\"errorCode\":\"RESERVATION_NOT_ACTIVE\"}");
            assertThrows(Conflict.class, () -> client(server).issue(tenant, order, reservation, operation));
            server.respond(200, "{}");
            assertThrows(Unavailable.class, () -> client(server).issue(tenant, order, reservation, operation));
        }
    }
}
