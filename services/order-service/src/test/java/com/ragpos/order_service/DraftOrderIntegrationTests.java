package com.ragpos.order_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.ragpos.order_service.adapter.out.client.AuthProfileClient;
import com.ragpos.order_service.application.command.CreateDraftOrder;
import com.ragpos.order_service.application.command.CreateDraftOrder.RequestConflict;
import com.ragpos.order_service.application.command.EditDraftOrder;
import com.ragpos.order_service.application.command.EditDraftOrder.Product;
import com.ragpos.order_service.application.command.EditDraftOrder.ProductCatalog;
import com.ragpos.order_service.application.query.FindOrder;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "SALES_TEST_JDBC_URL", matches = ".+")
class DraftOrderIntegrationTests {

    private static final String SCHEMA = "sales_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final UUID ACTOR = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID REJECTED_ACTOR = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Autowired
    private CreateDraftOrder createDraftOrder;

    @Autowired
    private FindOrder findOrder;

    @Autowired
    private EditDraftOrder editDraftOrder;

    @MockitoBean
    private ProductCatalog catalog;

    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) throws IOException {
        JdbcTemplate database = new JdbcTemplate(testDatabase(null));
        database.execute("CREATE SCHEMA " + SCHEMA);
        JdbcTemplate sales = new JdbcTemplate(testDatabase(SCHEMA));
        Path sql = Path.of("..", "..", "infra", "postgres", "sql");
        sales.execute(Files.readString(sql.resolve("common/operation_requests.sql")));
        sales.execute(Files.readString(sql.resolve("05_sales.sql")));
        sales.execute("""
                ALTER TABLE order_history ADD CONSTRAINT reject_test_actor
                CHECK (actor_user_id <> '00000000-0000-0000-0000-000000000002')
                """);
        registry.add("spring.datasource.url", () -> testDatabase(SCHEMA).getURL());
        registry.add("spring.datasource.username", () -> testDatabase(SCHEMA).getUser());
        registry.add("spring.datasource.password", () -> testDatabase(SCHEMA).getPassword());
    }

    @AfterAll
    static void removeSchema() {
        new JdbcTemplate(testDatabase(null)).execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    }

    @Test
    void savesDraftAndHistoryAndReplaysTheOriginalResult() {
        UUID tenant = UUID.randomUUID();
        var result = createDraftOrder.execute(tenant, ACTOR, "draft");

        assertEquals(ACTOR, result.createdBy());
        assertEquals("DRAFT", jdbc.queryForObject(
                "SELECT status FROM orders WHERE tenant_id = ? AND order_id = ?",
                String.class, tenant, result.orderId()));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM order_history
                WHERE tenant_id = ? AND order_id = ? AND actor_user_id = ? AND action = 'CREATE_ORDER'
                """, Integer.class, tenant, result.orderId(), ACTOR));
        assertEquals(result, createDraftOrder.execute(tenant, ACTOR, "draft"));
        assertEquals(1, orderCount(tenant));
    }

    @Test
    void scopesKeysToTenantsAndRejectsReuseByAnotherActor() {
        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();

        var original = createDraftOrder.execute(tenantA, ACTOR, "same-key");
        var otherTenant = createDraftOrder.execute(tenantB, ACTOR, "same-key");
        assertNotEquals(original.orderId(), otherTenant.orderId());
        assertThrows(RequestConflict.class,
                () -> createDraftOrder.execute(tenantA, REJECTED_ACTOR, "same-key"));
        assertEquals(1, orderCount(tenantA));
        assertEquals(1, orderCount(tenantB));
    }

    @Test
    void createsOnlyOneDraftWhenTheSameRequestArrivesConcurrently() throws Exception {
        UUID tenant = UUID.randomUUID();
        CountDownLatch start = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> {
                start.await();
                return createDraftOrder.execute(tenant, ACTOR, "concurrent");
            });
            var second = workers.submit(() -> {
                start.await();
                return createDraftOrder.execute(tenant, ACTOR, "concurrent");
            });
            start.countDown();

            assertEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            assertEquals(1, orderCount(tenant));
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void rollsBackOrderAndRequestWhenWritingHistoryFails() {
        UUID tenant = UUID.randomUUID();

        assertThrows(DataIntegrityViolationException.class,
                () -> createDraftOrder.execute(tenant, REJECTED_ACTOR, "rollback"));
        assertEquals(0, orderCount(tenant));
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM operation_requests WHERE tenant_id = ?", Integer.class, tenant));
        createDraftOrder.execute(tenant, ACTOR, "rollback");
        assertEquals(1, orderCount(tenant));
    }

    @Test
    void readsOnlyOrdersAllowedByTenantAndCreator() {
        UUID tenant = UUID.randomUUID();
        UUID otherUser = UUID.randomUUID();
        UUID orderId = createDraftOrder.execute(tenant, ACTOR, "read").orderId();

        assertEquals("DRAFT", findOrder.execute(tenant, ACTOR, false, orderId).orElseThrow().status());
        assertEquals(ACTOR, findOrder.execute(tenant, otherUser, true, orderId).orElseThrow().createdBy());
        assertTrue(findOrder.execute(tenant, otherUser, false, orderId).isEmpty());
        assertTrue(findOrder.execute(UUID.randomUUID(), ACTOR, true, orderId).isEmpty());
    }

    @Test
    void savesPriceSnapshotAndRecalculatesTotalsAndHistoryWhenItemsChange() {
        UUID tenant = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID orderId = createDraftOrder.execute(tenant, ACTOR, "items").orderId();
        when(catalog.findActive(tenant, productId)).thenReturn(Optional.of(product("12500")));
        editDraftOrder.add(tenant, ACTOR, orderId, productId, new BigDecimal("2"));
        var added = findOrder.execute(tenant, ACTOR, false, orderId).orElseThrow();
        assertEquals(new BigDecimal("25000.00"), added.totalAmount());
        assertEquals("Sample", added.items().getFirst().name());

        when(catalog.findActive(tenant, productId)).thenReturn(Optional.of(product("19900")));
        editDraftOrder.changeQuantity(tenant, ACTOR, orderId, productId, new BigDecimal("3"));
        var changed = findOrder.execute(tenant, ACTOR, false, orderId).orElseThrow();
        assertEquals(new BigDecimal("12500.00"), changed.items().getFirst().unitPrice());
        assertEquals(new BigDecimal("37500.00"), changed.totalAmount());

        editDraftOrder.remove(tenant, ACTOR, orderId, productId);
        var removed = findOrder.execute(tenant, ACTOR, false, orderId).orElseThrow();
        assertEquals(new BigDecimal("0.00"), removed.totalAmount());
        assertTrue(removed.items().isEmpty());
        assertEquals(3, jdbc.queryForObject(
                "SELECT count(*) FROM order_history WHERE order_id = ? AND details ->> 'product_id' = ?",
                Integer.class, orderId, productId.toString()));
        assertEquals(List.of("CREATE_ORDER", "ADD_ITEM", "CHANGE_ITEM_QUANTITY", "REMOVE_ITEM"),
                findOrder.history(tenant, ACTOR, false, orderId).orElseThrow().stream()
                        .map(FindOrder.HistoryEntry::action).toList());
        assertTrue(findOrder.history(UUID.randomUUID(), ACTOR, true, orderId).isEmpty());
    }

    @Test
    void blocksEditsFromOtherUsersAndTenantsAndOnConfirmedOrders() {
        UUID tenant = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID orderId = createDraftOrder.execute(tenant, ACTOR, "secured-items").orderId();
        assertThrows(EditDraftOrder.NotFound.class,
                () -> editDraftOrder.remove(UUID.randomUUID(), ACTOR, orderId, productId));
        assertThrows(EditDraftOrder.NotFound.class,
                () -> editDraftOrder.remove(tenant, UUID.randomUUID(), orderId, productId));
        jdbc.update("UPDATE orders SET status = 'AWAITING_PAYMENT' WHERE order_id = ?", orderId);
        assertThrows(EditDraftOrder.Conflict.class,
                () -> editDraftOrder.remove(tenant, ACTOR, orderId, productId));
    }

    @Test
    void rejectsAmountsRequiringRoundingWithoutWritingAnItem() {
        UUID tenant = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID orderId = createDraftOrder.execute(tenant, ACTOR, "rounding").orderId();
        when(catalog.findActive(tenant, productId)).thenReturn(Optional.of(product("2.03")));
        assertThrows(EditDraftOrder.InvalidItem.class,
                () -> editDraftOrder.add(tenant, ACTOR, orderId, productId, new BigDecimal("0.125")));
        assertTrue(findOrder.execute(tenant, ACTOR, false, orderId).orElseThrow().items().isEmpty());
    }

    private static Product product(String price) {
        return new Product("SKU-1", "Sample", "kg", 3, new BigDecimal(price), "VND");
    }

    @Test
    void readsAuthProfileOverHttpUsingBearerHeader() throws IOException {
        UUID tenant = UUID.randomUUID();
        HttpServer auth = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        auth.createContext("/api/auth/me", exchange -> {
            try (exchange) {
                if (!"Bearer sample".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                byte[] profile = """
                        {"userId":"%s","tenantId":"%s","permissions":["sales.order.create"],
                         "mustChangePassword":false,"mustSetupPin":false,"role":"SALES_STAFF"}
                        """.formatted(ACTOR, tenant).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, profile.length);
                exchange.getResponseBody().write(profile);
            }
        });
        auth.start();
        try {
            var result = new AuthProfileClient("http://127.0.0.1:" + auth.getAddress().getPort())
                    .authenticate("Bearer sample");
            assertEquals(tenant, result.tenantId());
            assertEquals(ACTOR, result.userId());
            assertTrue(result.allows("sales.order.create"));
        } finally {
            auth.stop(0);
        }
    }

    private int orderCount(UUID tenant) {
        return jdbc.queryForObject("SELECT count(*) FROM orders WHERE tenant_id = ?", Integer.class, tenant);
    }

    private static PGSimpleDataSource testDatabase(String schema) {
        PGSimpleDataSource database = new PGSimpleDataSource();
        database.setURL(System.getenv("SALES_TEST_JDBC_URL"));
        if (schema != null) {
            database.setCurrentSchema(schema);
        }
        return database;
    }
}
