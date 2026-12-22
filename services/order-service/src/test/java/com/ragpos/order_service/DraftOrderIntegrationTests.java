package com.ragpos.order_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import com.ragpos.order_service.adapter.out.client.AuthProfileClient;
import com.ragpos.order_service.adapter.out.client.InventoryHttpClient;
import com.ragpos.order_service.adapter.out.client.StubServer;
import com.ragpos.order_service.application.command.CompleteCashOrder;
import com.ragpos.order_service.application.command.CreateDraftOrder;
import com.ragpos.order_service.application.command.CreateDraftOrder.RequestConflict;
import com.ragpos.order_service.application.command.EditDraftOrder;
import com.ragpos.order_service.application.command.EditDraftOrder.Product;
import com.ragpos.order_service.application.command.EditDraftOrder.ProductCatalog;
import com.ragpos.order_service.application.command.ManageOrderLifecycle;
import com.ragpos.order_service.application.command.VerifyAndCloseUnpaid;
import com.ragpos.common.security.AuthenticationFilter;
import com.ragpos.order_service.application.query.FindOrder;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
@EnabledIfEnvironmentVariable(named = "SALES_TEST_JDBC_URL", matches = ".+")
class DraftOrderIntegrationTests {

    private static final String SCHEMA = "sales_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final UUID ACTOR = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID REJECTED_ACTOR = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final String INVENTORY_CREDENTIAL = UUID.randomUUID().toString();

    @LocalServerPort
    private int port;

    @Autowired
    private CreateDraftOrder createDraftOrder;

    @Autowired
    private FindOrder findOrder;

    @Autowired
    private EditDraftOrder editDraftOrder;

    @MockitoBean
    private ProductCatalog catalog;

    @Autowired
    private ManageOrderLifecycle lifecycle;

    @Autowired
    private CompleteCashOrder cashCheckout;

    @MockitoBean
    private ManageOrderLifecycle.Inventory inventory;

    @MockitoBean
    private ManageOrderLifecycle.Payment payment;

    @MockitoBean
    private AuthProfileClient auth;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private WebApplicationContext web;

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) throws IOException {
        JdbcTemplate database = new JdbcTemplate(testDatabase(null));
        database.execute("CREATE SCHEMA " + SCHEMA);
        JdbcTemplate sales = new JdbcTemplate(testDatabase(SCHEMA));
        Path sql = Path.of("..", "..", "infra", "postgres", "sql");
        sales.execute(Files.readString(sql.resolve("common/operation_requests.sql")));
        sales.execute(Files.readString(sql.resolve("common/outbox_events.sql")));
        sales.execute(Files.readString(sql.resolve("05_sales.sql")));
        sales.execute(Files.readString(sql.resolve("05_sales_order_discount.sql")));
        sales.execute(Files.readString(sql.resolve("05_sales_payment_methods.sql")));
        sales.execute("""
                ALTER TABLE order_history ADD CONSTRAINT reject_test_actor
                CHECK (actor_user_id <> '00000000-0000-0000-0000-000000000002')
                """);
        registry.add("spring.datasource.url", () -> testDatabase(SCHEMA).getURL());
        registry.add("spring.datasource.username", () -> testDatabase(SCHEMA).getUser());
        registry.add("spring.datasource.password", () -> testDatabase(SCHEMA).getPassword());
        registry.add("ORDER_INVENTORY_CLOSE_CREDENTIAL", () -> INVENTORY_CREDENTIAL);
    }

    @AfterAll
    static void removeSchema() {
        new JdbcTemplate(testDatabase(null)).execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    }

    @Test
    void retriesUnknownCloseWithSameKeyAndReplaysCommittedResult() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, UUID.randomUUID());
        UUID reservation = reserve(tenant, order);
        UUID differentOrder = UUID.randomUUID();
        String key = "close-unpaid:" + reservation;
        String path = "/internal/orders/{orderId}/verify-and-close-unpaid";
        String body = """
                {"tenantId":"%s","orderId":"%s","reservationId":"%s"}
                """.formatted(tenant, order, reservation);
        var mvc = MockMvcBuilders.webAppContextSetup(web).addFilters(
                (AuthenticationFilter) web.getBean("ragposAuthenticationFilter", org.springframework.boot.web.servlet
                        .FilterRegistrationBean.class).getFilter()).build();
        var allowed = post(path, order).header("X-Internal-Service-Credential", INVENTORY_CREDENTIAL)
                .header("X-Tenant-Id", tenant).header("Idempotency-Key", key)
                .contentType("application/json").content(body);
        mvc.perform(post(path, order).header("X-Tenant-Id", tenant).header("Idempotency-Key", key)
                        .contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(path, order).header("X-Internal-Service-Credential", INVENTORY_CREDENTIAL)
                        .header("X-Tenant-Id", UUID.randomUUID()).header("Idempotency-Key", key)
                        .contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        verifyNoInteractions(payment);
        when(payment.verifyAndCloseUnpaid(tenant, order))
                .thenThrow(new ManageOrderLifecycle.Unavailable("Response lost after Payment committed"))
                .thenReturn(new VerifyAndCloseUnpaid.Result(VerifyAndCloseUnpaid.Outcome.CLOSED_UNPAID, null, null));
        mvc.perform(allowed).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("UNKNOWN"));
        mvc.perform(allowed).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("CLOSED_UNPAID"));
        mvc.perform(allowed).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("CLOSED_UNPAID"));
        mvc.perform(post(path, differentOrder).header("X-Internal-Service-Credential", INVENTORY_CREDENTIAL)
                        .header("X-Tenant-Id", tenant).header("Idempotency-Key", key).contentType("application/json")
                        .content(body.replace(order.toString(), differentOrder.toString())))
                .andExpect(status().isConflict());
        verify(payment, times(2)).verifyAndCloseUnpaid(tenant, order);
    }

    @Test
    void acknowledgesExpiryOnlyAfterCommitAndDeduplicatesRetries() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, UUID.randomUUID());
        UUID reservation = reserve(tenant, order);
        UUID event = UUID.randomUUID();
        var client = HttpClient.newHttpClient();

        jdbc.execute("""
                CREATE FUNCTION reject_expiry_at_commit() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                  RAISE EXCEPTION 'Forced expiry commit failure';
                END;
                $$
                """);
        try {
            jdbc.execute("""
                    CREATE CONSTRAINT TRIGGER reject_expiry_at_commit
                    AFTER INSERT ON order_history DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
                    WHEN (NEW.order_id = '%s' AND NEW.action = 'RESERVATION_EXPIRED')
                    EXECUTE FUNCTION reject_expiry_at_commit()
                    """.formatted(order));
            assertEquals(500, sendExpiry(client, expiryRequest(tenant, order, reservation, event)));
            assertEquals("AWAITING_PAYMENT", orderStatus(tenant, order));
            assertEquals(0, expiryHistoryCount(tenant, order));
            assertTrue(expiryOutcomes(tenant, event).isEmpty());
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS reject_expiry_at_commit ON order_history");
            jdbc.execute("DROP FUNCTION reject_expiry_at_commit()");
        }

        assertEquals(204, sendExpiry(client, expiryRequest(tenant, order, reservation, event)));
        assertEquals("CANCELLED", orderStatus(tenant, order));
        assertEquals(List.of("APPLIED"), expiryOutcomes(tenant, event));
        assertEquals(204, sendExpiry(client, expiryRequest(tenant, order, reservation, event)));
        assertEquals(1, expiryHistoryCount(tenant, order));
        assertEquals(409, sendExpiry(client, expiryRequest(tenant, order, UUID.randomUUID(), event)));
        verifyNoInteractions(payment);
    }

    @Test
    void acknowledgesStaleExpiryWithoutChangingTheCurrentReservation() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, UUID.randomUUID());
        UUID oldReservation = reserve(tenant, order);
        UUID reservation = UUID.randomUUID();
        jdbc.update("UPDATE orders SET reservation_id = ? WHERE tenant_id = ? AND order_id = ?",
                reservation, tenant, order);
        UUID event = UUID.randomUUID();
        var client = HttpClient.newHttpClient();

        assertEquals(403, sendExpiry(client, expiryRequest(tenant, order, oldReservation, event)
                .setHeader("X-Tenant-Id", UUID.randomUUID().toString())));
        assertEquals(401, sendExpiry(client, expiryRequest(tenant, order, oldReservation, event)
                .setHeader("X-Internal-Service-Credential", "wrong")));
        assertTrue(expiryOutcomes(tenant, event).isEmpty());
        assertEquals(204, sendExpiry(client, expiryRequest(tenant, order, oldReservation, event)));
        assertEquals(204, sendExpiry(client, expiryRequest(tenant, order, oldReservation, event)));
        assertEquals(List.of("IGNORED_STALE"), expiryOutcomes(tenant, event));
        assertEquals("AWAITING_PAYMENT", orderStatus(tenant, order));
        assertEquals(reservation, jdbc.queryForObject("""
                SELECT reservation_id FROM orders WHERE tenant_id = ? AND order_id = ?
                """, UUID.class, tenant, order));
        assertEquals(0, expiryHistoryCount(tenant, order));
        verifyNoInteractions(payment);
    }

    private static int sendExpiry(HttpClient client, HttpRequest.Builder request) throws IOException, InterruptedException {
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private HttpRequest.Builder expiryRequest(UUID tenant, UUID order, UUID reservation, UUID event) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/internal/orders/events"))
                .header("Content-Type", "application/json")
                .header("X-Internal-Service-Credential", INVENTORY_CREDENTIAL)
                .header("X-Tenant-Id", tenant.toString()).header("Idempotency-Key", event.toString())
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"eventId":"%s","tenantId":"%s","sourceService":"inventory-service",
                         "eventType":"RESERVATION_EXPIRED","schemaVersion":1,"aggregateType":"RESERVATION",
                         "aggregateId":"%s","occurredAt":"2026-12-18T09:10:00Z",
                         "payload":{"reservationId":"%s","orderId":"%s",
                                    "expiredAt":"2026-12-18T09:10:00Z","reasonCode":"EXPIRED"}}
                        """.formatted(event, tenant, reservation, reservation, order)));
    }

    private int expiryHistoryCount(UUID tenant, UUID order) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM order_history
                WHERE tenant_id = ? AND order_id = ? AND action = 'RESERVATION_EXPIRED'
                """, Integer.class, tenant, order);
    }

    private List<String> expiryOutcomes(UUID tenant, UUID event) {
        return jdbc.queryForList("""
                SELECT result_data ->> 'outcome' FROM operation_requests
                WHERE tenant_id = ? AND operation_type = 'RESERVATION_EXPIRED' AND request_key = ?
                """, String.class, tenant, event.toString());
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
    void roundsEachLineHalfUpBeforeSummingTheOrder() {
        UUID tenant = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID otherProductId = UUID.randomUUID();
        UUID orderId = createDraftOrder.execute(tenant, ACTOR, "rounding").orderId();
        when(catalog.findActive(tenant, productId)).thenReturn(Optional.of(product("2.03")));
        when(catalog.findActive(tenant, otherProductId)).thenReturn(Optional.of(product("2.01")));
        editDraftOrder.add(tenant, ACTOR, orderId, productId, new BigDecimal("0.122"));
        editDraftOrder.add(tenant, ACTOR, orderId, otherProductId, new BigDecimal("0.500"));
        var order = findOrder.execute(tenant, ACTOR, false, orderId).orElseThrow();
        assertEquals(List.of(new BigDecimal("0.25"), new BigDecimal("1.01")),
                order.items().stream().map(FindOrder.Item::grossAmount).sorted().toList());
        assertEquals(2, order.items().stream().map(FindOrder.Item::orderItemId).filter(java.util.Objects::nonNull)
                .distinct().count());
        assertEquals(new BigDecimal("1.26"), order.totalAmount());

        editDraftOrder.changeQuantity(tenant, ACTOR, orderId, productId, new BigDecimal("0.500"));
        order = findOrder.execute(tenant, ACTOR, false, orderId).orElseThrow();
        assertEquals(new BigDecimal("2.03"), order.totalAmount());
    }

    private static Product product(String price) {
        return new Product("SKU-1", "Sample", "kg", 3, new BigDecimal(price), "VND");
    }

    @Test
    void confirmsAndCancelsReservedOrderOnceAcrossRetries() {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, UUID.randomUUID());
        UUID reservation = UUID.randomUUID();
        when(inventory.reserve(eq(tenant), eq(order), any(), any())).thenReturn(Optional.of(reservation));

        lifecycle.confirm(tenant, ACTOR, order);
        lifecycle.confirm(tenant, ACTOR, order);
        verify(inventory).reserve(eq(tenant), eq(order), any(), any());
        assertEquals("AWAITING_PAYMENT", orderStatus(tenant, order));
        assertEquals(reservation, jdbc.queryForObject(
                "SELECT reservation_id FROM orders WHERE order_id = ?", UUID.class, order));

        when(payment.closeUnpaidOrder(tenant, order, ACTOR)).thenReturn(true);
        lifecycle.cancel(tenant, ACTOR, order, "Customer changed their mind");
        lifecycle.cancel(tenant, ACTOR, order, "Customer changed their mind");
        verify(inventory).release(tenant, order, reservation);
        assertEquals("CANCELLED", orderStatus(tenant, order));
        assertEquals(List.of("CREATE_ORDER", "ADD_ITEM", "CONFIRM_ORDER", "CANCEL_ORDER"),
                findOrder.history(tenant, ACTOR, false, order).orElseThrow().stream()
                        .map(FindOrder.HistoryEntry::action).toList());
    }

    @Test
    void rejectsEmptyDraftAndKeepsOrderDraftAfterDefinitiveStockRefusal() {
        UUID tenant = UUID.randomUUID();
        UUID emptyOrder = createDraftOrder.execute(tenant, ACTOR, "empty-confirm").orderId();
        assertThrows(ManageOrderLifecycle.Conflict.class, () -> lifecycle.confirm(tenant, ACTOR, emptyOrder));
        verifyNoInteractions(inventory);

        UUID productId = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, productId);
        when(inventory.reserve(eq(tenant), eq(order), any(), any())).thenReturn(Optional.empty());
        assertThrows(ManageOrderLifecycle.Conflict.class, () -> lifecycle.confirm(tenant, ACTOR, order));
        assertEquals("DRAFT", orderStatus(tenant, order));
        editDraftOrder.remove(tenant, ACTOR, order, productId);
    }

    @Test
    void retriesUnknownReservationWithTheSameOperationAndFreezesEditingUntilReconciled() {
        UUID tenant = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, productId);
        UUID reservation = UUID.randomUUID();
        when(inventory.reserve(eq(tenant), eq(order), any(), any()))
                .thenThrow(new ManageOrderLifecycle.Unavailable("Reservation outcome unknown"));

        assertThrows(ManageOrderLifecycle.Unavailable.class, () -> lifecycle.confirm(tenant, ACTOR, order));
        assertEquals("DRAFT", orderStatus(tenant, order));
        assertThrows(EditDraftOrder.Conflict.class, () -> editDraftOrder.remove(tenant, ACTOR, order, productId));
        assertThrows(EditDraftOrder.Conflict.class,
                () -> editDraftOrder.setDiscount(tenant, ACTOR, order, productId, BigDecimal.ONE));
        assertThrows(ManageOrderLifecycle.Conflict.class, () -> lifecycle.cancel(tenant, ACTOR, order, "Cancel"));
        UUID attempt = jdbc.queryForObject("""
                SELECT operation_id FROM operation_requests WHERE tenant_id = ?
                  AND operation_type = 'RESERVE_ORDER' AND request_key = ?
                """, UUID.class, tenant, order.toString());
        doReturn(Optional.of(reservation)).when(inventory).reserve(eq(tenant), eq(order), eq(attempt),
                argThat(lines -> lines.size() == 1 && productId.equals(lines.getFirst().productId())
                        && new BigDecimal("2.000").equals(lines.getFirst().quantity())));
        lifecycle.confirm(tenant, ACTOR, order);
        assertEquals("AWAITING_PAYMENT", orderStatus(tenant, order));
    }

    @ParameterizedTest
    @ValueSource(ints = {25000, 26000})
    void priceChangeUpdatesDraftThenRequiresAConfirmationWithANewOperation(int newPrice) throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID order = createDraftOrder.execute(tenant, ACTOR, "p15").orderId();
        when(catalog.findActive(tenant, productId)).thenReturn(Optional.of(
                new Product("SKU-1", "Sample", "kg", 3, new BigDecimal("25000"), "VND", 3L)));
        editDraftOrder.add(tenant, ACTOR, order, productId, new BigDecimal("2"));
        editDraftOrder.setDiscount(tenant, ACTOR, order, productId, new BigDecimal("1000"));
        UUID item = jdbc.queryForObject("SELECT order_item_id FROM order_items WHERE order_id = ?", UUID.class, order);
        when(catalog.findActive(tenant, productId)).thenReturn(Optional.of(
                new Product("SKU-1", "Sample", "kg", 3, BigDecimal.valueOf(newPrice), "VND", 4L)));
        var attempts = new java.util.ArrayList<UUID>();
        UUID reservation = UUID.randomUUID();
        when(inventory.reserve(eq(tenant), eq(order), any(), any())).thenAnswer(call -> {
            attempts.add(call.getArgument(2));
            List<ManageOrderLifecycle.StockItem> lines = call.getArgument(3);
            var line = lines.getFirst();
            if (attempts.size() == 1) {
                assertEquals(3L, line.expectedProductVersion());
                throw new ManageOrderLifecycle.PriceChanged(List.of(new ManageOrderLifecycle.PriceChange(
                        item, productId, BigDecimal.valueOf(newPrice), "ACTIVE", null)));
            }
            assertEquals(4L, line.expectedProductVersion());
            assertEquals(BigDecimal.valueOf(newPrice).setScale(2), line.expectedUnitPrice());
            return Optional.of(reservation);
        });
        String authHeader = "Bearer p15";
        when(auth.authenticate(authHeader, null)).thenReturn(new AuthProfileClient.Profile(ACTOR, tenant,
                Set.of("sales.order.create"), false, false));
        var mvc = MockMvcBuilders.webAppContextSetup(web).build();
        var confirm = post("/api/orders/{id}/confirm", order).header("Authorization", authHeader);
        mvc.perform(confirm).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("PRICE_CHANGED_BEFORE_RESERVE"))
                .andExpect(jsonPath("$.lineErrors[0].currentSellingPrice").value(newPrice));
        assertEquals("DRAFT", orderStatus(tenant, order));
        assertEquals(BigDecimal.valueOf(newPrice * 2L - 1000).setScale(2), jdbc.queryForObject(
                "SELECT total_amount FROM orders WHERE order_id = ?", BigDecimal.class, order));
        verifyNoInteractions(payment);
        mvc.perform(confirm).andExpect(status().isNoContent());
        assertEquals("AWAITING_PAYMENT", orderStatus(tenant, order));
        assertEquals(2, attempts.size());
        assertNotEquals(attempts.getFirst(), attempts.getLast());
    }

    @Test
    void doesNotCallPaymentForAnExpiredReservationOnNewCashCheckout() {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, UUID.randomUUID());
        UUID reservation = reserve(tenant, order);
        doThrow(new ManageOrderLifecycle.Conflict("Reservation expired"))
                .when(inventory).requirePayable(tenant, order, reservation);
        assertThrows(ManageOrderLifecycle.Conflict.class, () ->
                cashCheckout.execute(tenant, ACTOR, order, "expired-cash", new BigDecimal("25000"), null));
        assertEquals("AWAITING_PAYMENT", orderStatus(tenant, order));
        verifyNoInteractions(payment);
        verify(inventory, never()).issue(eq(tenant), eq(order), any(), any());
    }

    @Test
    void cashCompletesFromInventoryLedgerAfterIssueResponseIsLost() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID product = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, product);
        UUID reservation = reserve(tenant, order);
        UUID item = jdbc.queryForObject("SELECT order_item_id FROM order_items WHERE order_id = ?", UUID.class, order);
        UUID paymentId = UUID.randomUUID();
        UUID stockOperation = UUID.randomUUID();
        Instant paidAt = Instant.parse("2026-12-18T09:01:00Z");
        try (var server = new StubServer()) {
            var client = new InventoryHttpClient(JdbcClient.create(jdbc), server.url(), "inventory-test");
            doReturn(Optional.of(new ManageOrderLifecycle.CashPayment(paymentId, paidAt)))
                    .when(payment).collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(),
                            any(), eq("VND"), any(), any());
            when(inventory.issue(eq(tenant), eq(order), eq(reservation), any())).thenAnswer(call ->
                    client.issue(tenant, order, reservation, call.getArgument(3)));
            server.router = call -> {
                if ("POST".equals(call.method())) {
                    return new StubServer.Reply(503, "{}");
                }
                return new StubServer.Reply(200, """
                        {"reservationId":"%s","orderId":"%s","status":"COMMITTED","stockOperationId":"%s",
                         "items":[{"orderItemId":"%s","productId":"%s","quantity":2}],
                         "lineTransactions":[{"orderItemId":"%s","productId":"%s","saleTransactionId":"%s"}]}
                        """.formatted(reservation, order, stockOperation, item, product, item, product, UUID.randomUUID()));
            };
            cashCheckout.execute(tenant, ACTOR, order, "cash-lost-issue-response", new BigDecimal("25000"), null);
            assertEquals("COMPLETED", orderStatus(tenant, order));
            assertEquals(stockOperation, jdbc.queryForObject(
                    "SELECT stock_operation_id FROM orders WHERE order_id = ?", UUID.class, order));
            var proof = tools.jackson.databind.json.JsonMapper.builder().build().readTree(server.calls.getFirst().body());
            assertEquals(paymentId.toString(), proof.path("paymentId").asText());
            assertEquals(paidAt.toString(), proof.path("paidAt").asText());
            assertEquals(item.toString(), proof.path("items").get(0).path("orderItemId").asText());
            assertEquals(2, server.calls.size());
        }
    }

    @Test
    void keepsReservedOrderOpenWhenPaymentOrStockReleaseCannotBeConfirmed() {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, UUID.randomUUID());
        UUID reservation = UUID.randomUUID();
        when(inventory.reserve(eq(tenant), eq(order), any(), any())).thenReturn(Optional.of(reservation));
        lifecycle.confirm(tenant, ACTOR, order);

        when(payment.closeUnpaidOrder(tenant, order, ACTOR)).thenReturn(false, true);
        assertThrows(ManageOrderLifecycle.Conflict.class, () -> lifecycle.cancel(tenant, ACTOR, order, "Cancel"));
        verify(inventory, never()).release(tenant, order, reservation);
        doThrow(new ManageOrderLifecycle.Unavailable("Release outcome unknown"))
                .when(inventory).release(tenant, order, reservation);
        assertThrows(ManageOrderLifecycle.Unavailable.class,
                () -> lifecycle.cancel(tenant, ACTOR, order, "Cancel"));
        assertEquals("AWAITING_PAYMENT", orderStatus(tenant, order));
    }

    @Test
    void cancelsDraftWithoutCallingOtherServicesAndRejectsOtherTenant() {
        UUID tenant = UUID.randomUUID();
        UUID order = createDraftOrder.execute(tenant, ACTOR, "draft-cancel").orderId();
        assertThrows(ManageOrderLifecycle.NotFound.class,
                () -> lifecycle.cancel(UUID.randomUUID(), ACTOR, order, "Cancel"));
        lifecycle.cancel(tenant, ACTOR, order, "Cancel");
        assertEquals("CANCELLED", orderStatus(tenant, order));
        verifyNoInteractions(inventory, payment);
    }

    private UUID orderWithProduct(UUID tenant, UUID productId) {
        UUID order = createDraftOrder.execute(tenant, ACTOR, "lifecycle").orderId();
        when(catalog.findActive(tenant, productId)).thenReturn(Optional.of(product("12500")));
        editDraftOrder.add(tenant, ACTOR, order, productId, new BigDecimal("2"));
        return order;
    }

    @Test
    void recoversLostKeyWithoutStartingAnotherCollection() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, UUID.randomUUID());
        UUID reservation = reserve(tenant, order);
        String path = "/api/orders/" + order + "/payments/cash/recover";
        var mvc = MockMvcBuilders.webAppContextSetup(web).build();
        allowOrderList("Bearer own", tenant, "sales.order.create");
        allowOrderList("Bearer read", tenant, "sales.order.read.own");
        allowOrderList("Bearer outside", UUID.randomUUID(), "sales.order.create");
        mvc.perform(post(path).header("Authorization", "Bearer read")).andExpect(status().isForbidden());
        mvc.perform(post(path).header("Authorization", "Bearer outside")).andExpect(status().isNotFound());
        mvc.perform(post(path).header("Authorization", "Bearer own")).andExpect(status().isConflict());
        verifyNoInteractions(payment);

        when(payment.collectCash(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new ManageOrderLifecycle.Unavailable("Response lost"));
        assertThrows(ManageOrderLifecycle.Unavailable.class,
                () -> cashCheckout.execute(tenant, ACTOR, order, "lost", new BigDecimal("30000"), null));
        var operation = ArgumentCaptor.forClass(UUID.class);
        verify(payment).collectCash(any(), any(), any(), any(), operation.capture(), any(), any(), any(), any());
        UUID id = operation.getValue();
        var paid = new ManageOrderLifecycle.CashPayment(UUID.randomUUID(), Instant.now());
        when(payment.lookupCash(tenant, order, id)).thenThrow(new ManageOrderLifecycle.Unavailable("Pending"))
                .thenReturn(Optional.of(paid));
        when(inventory.issue(tenant, order, reservation, id))
                .thenThrow(new ManageOrderLifecycle.Unavailable("Stock timeout")).thenReturn(UUID.randomUUID());
        mvc.perform(post(path).header("Authorization", "Bearer own")).andExpect(status().isServiceUnavailable());
        assertEquals("AWAITING_PAYMENT", orderStatus(tenant, order));
        mvc.perform(post(path).header("Authorization", "Bearer own")).andExpect(status().isServiceUnavailable());
        assertEquals("PAID_PENDING_STOCK", orderStatus(tenant, order));
        mvc.perform(post(path).header("Authorization", "Bearer own")).andExpect(status().isNoContent());
        mvc.perform(post(path).header("Authorization", "Bearer own")).andExpect(status().isNoContent());
        verify(payment, times(2)).lookupCash(tenant, order, id);
        verify(payment).collectCash(any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(inventory, times(2)).issue(tenant, order, reservation, id);
        assertEquals(1, completionEvents(tenant, order));
        assertEquals(paid.paymentId(), findOrder.receipt(tenant, ACTOR, false, order).orElseThrow().paymentId());
    }

    @Test
    void transferCheckoutCollectsTheTotalAndCarriesTheMethodToTheOrderAndItsEvent() {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, UUID.randomUUID());
        UUID reservation = reserve(tenant, order);
        when(payment.collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(), eq(new BigDecimal("25000.00")),
                eq("VND"), eq(new BigDecimal("25000.00")), eq("TRANSFER")))
                .thenReturn(Optional.of(new ManageOrderLifecycle.CashPayment(UUID.randomUUID(), Instant.now())));
        when(inventory.issue(eq(tenant), eq(order), eq(reservation), any())).thenReturn(UUID.randomUUID());

        // whatever the client sends as cashReceived, a transfer is exactly the order total
        cashCheckout.execute(tenant, ACTOR, order, "transfer-1", null, "transfer");
        assertThrows(ManageOrderLifecycle.Conflict.class,
                () -> cashCheckout.execute(tenant, ACTOR, order, "transfer-1", new BigDecimal("25000.00"), "CASH"));
        assertThrows(CompleteCashOrder.InvalidCash.class,
                () -> cashCheckout.execute(tenant, ACTOR, order, "card-1", null, "CARD"));

        assertEquals("COMPLETED", orderStatus(tenant, order));
        assertEquals("TRANSFER", jdbc.queryForObject("SELECT payment_method FROM orders WHERE order_id = ?", String.class, order));
        assertEquals("TRANSFER", jdbc.queryForObject("""
                SELECT payload ->> 'payment_method' FROM outbox_events WHERE aggregate_id = ?
                """, String.class, order));
    }

    @Test
    void resumesStockAfterCashPaymentWithoutCollectingAgainAndProducesReceiptAndOneEvent() {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, UUID.randomUUID());
        UUID reservation = reserve(tenant, order);
        UUID paymentId = UUID.randomUUID();
        UUID stockId = UUID.randomUUID();
        when(payment.collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(), eq(new BigDecimal("25000.00")), eq("VND"), any(), any()))
                .thenReturn(Optional.of(new ManageOrderLifecycle.CashPayment(paymentId, Instant.now())));
        when(inventory.issue(eq(tenant), eq(order), eq(reservation), any()))
                .thenThrow(new ManageOrderLifecycle.Unavailable("Stock outcome unknown")).thenReturn(stockId);

        assertThrows(ManageOrderLifecycle.Unavailable.class,
                () -> cashCheckout.execute(tenant, ACTOR, order, "cash-1", new BigDecimal("25000.00"), null));
        assertEquals("PAID_PENDING_STOCK", orderStatus(tenant, order));
        assertEquals(0, completionEvents(tenant, order));
        assertTrue(findOrder.receipt(tenant, ACTOR, false, order).isEmpty());
        assertThrows(ManageOrderLifecycle.Conflict.class,
                () -> cashCheckout.execute(tenant, ACTOR, order, "different-key", new BigDecimal("25000.00"), null));

        cashCheckout.execute(tenant, ACTOR, order, "cash-1", new BigDecimal("25000.00"), null);
        cashCheckout.execute(tenant, ACTOR, order, "cash-1", new BigDecimal("25000.00"), null);
        verify(payment).collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(),
                eq(new BigDecimal("25000.00")), eq("VND"), any(), any());
        var issueIds = ArgumentCaptor.forClass(UUID.class);
        verify(inventory, times(2)).issue(eq(tenant), eq(order), eq(reservation), issueIds.capture());
        assertEquals(issueIds.getAllValues().getFirst(), issueIds.getAllValues().getLast());
        assertEquals("COMPLETED", orderStatus(tenant, order));
        assertEquals(1, completionEvents(tenant, order));
        assertEquals(stockId.toString(), jdbc.queryForObject("""
                SELECT payload ->> 'stock_operation_id' FROM outbox_events WHERE aggregate_id = ?
                """, String.class, order));
        var receipt = findOrder.receipt(tenant, ACTOR, false, order).orElseThrow();
        assertEquals(paymentId, receipt.paymentId());
        assertEquals(new BigDecimal("25000.00"), receipt.totalAmount());
        assertEquals(1, receipt.items().size());
        assertTrue(findOrder.receipt(UUID.randomUUID(), ACTOR, true, order).isEmpty());
    }

    @Test
    void reusesPaymentOperationWhenTheFirstResponseIsUnknown() {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, UUID.randomUUID());
        UUID reservation = reserve(tenant, order);
        when(payment.collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(), any(), eq("VND"), any(), any()))
                .thenThrow(new ManageOrderLifecycle.Unavailable("Payment outcome unknown"))
                .thenReturn(Optional.of(new ManageOrderLifecycle.CashPayment(UUID.randomUUID(), Instant.now())));
        when(inventory.issue(eq(tenant), eq(order), eq(reservation), any())).thenReturn(UUID.randomUUID());

        assertThrows(ManageOrderLifecycle.Unavailable.class, () -> cashCheckout.execute(tenant, ACTOR, order, "cash", new BigDecimal("25000.00"), null));
        assertEquals("AWAITING_PAYMENT", orderStatus(tenant, order));
        verify(inventory, never()).issue(eq(tenant), eq(order), eq(reservation), any());
        cashCheckout.execute(tenant, ACTOR, order, "cash", new BigDecimal("25000.00"), null);
        var paymentOperations = ArgumentCaptor.forClass(UUID.class);
        verify(payment, times(2)).collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), paymentOperations.capture(),
                eq(new BigDecimal("25000.00")), eq("VND"), any(), any());
        assertEquals(paymentOperations.getAllValues().getFirst(), paymentOperations.getAllValues().getLast());
        assertEquals(1, completionEvents(tenant, order));
    }

    @Test
    void replaysEachDefinitiveCashRefusalWithoutCollectingAgain() {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, UUID.randomUUID());
        UUID reservation = reserve(tenant, order);
        when(payment.collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(), any(), eq("VND"), any(), any()))
                .thenReturn(Optional.empty(), Optional.empty());

        for (String key : List.of("cash-A", "cash-B", "cash-A", "cash-B")) {
            var refusal = assertThrows(ManageOrderLifecycle.Conflict.class,
                    () -> cashCheckout.execute(tenant, ACTOR, order, key, new BigDecimal("25000.00"), null));
            assertEquals("Cash payment was refused", refusal.getMessage());
        }
        var operations = ArgumentCaptor.forClass(UUID.class);
        verify(payment, times(2)).collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), operations.capture(),
                eq(new BigDecimal("25000.00")), eq("VND"), any(), any());
        assertNotEquals(operations.getAllValues().getFirst(), operations.getAllValues().getLast());
        assertEquals("AWAITING_PAYMENT", orderStatus(tenant, order));
        assertEquals(0, completionEvents(tenant, order));
        verify(inventory, never()).issue(eq(tenant), eq(order), eq(reservation), any());
    }

    @Test
    void rejectsAConcurrentCheckoutWithAnotherKey() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, UUID.randomUUID());
        UUID reservation = reserve(tenant, order);
        var collectionStarted = new CountDownLatch(1);
        var releaseCollection = new CountDownLatch(1);
        when(payment.collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(), any(), eq("VND"), any(), any()))
                .thenAnswer(invocation -> {
                    collectionStarted.countDown();
                    assertTrue(releaseCollection.await(10, TimeUnit.SECONDS));
                    return Optional.of(new ManageOrderLifecycle.CashPayment(UUID.randomUUID(), Instant.now()));
                });
        when(inventory.issue(eq(tenant), eq(order), eq(reservation), any())).thenReturn(UUID.randomUUID());
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> cashCheckout.execute(tenant, ACTOR, order, "first-key", new BigDecimal("25000.00"), null));
            try {
                assertTrue(collectionStarted.await(10, TimeUnit.SECONDS));
                assertThrows(ManageOrderLifecycle.Conflict.class,
                        () -> cashCheckout.execute(tenant, ACTOR, order, "second-key", new BigDecimal("25000.00"), null));
            } finally {
                releaseCollection.countDown();
            }
            first.get(10, TimeUnit.SECONDS);
        }
        verify(payment).collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(), any(), eq("VND"), any(), any());
        assertEquals(1, completionEvents(tenant, order));
    }

    @Test
    void rollsBackCompletionWhenTheOutboxWriteFailsAndFinishesOnRetry() {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, UUID.randomUUID());
        UUID reservation = reserve(tenant, order);
        UUID stockId = UUID.randomUUID();
        when(payment.collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(), any(), eq("VND"), any(), any()))
                .thenReturn(Optional.of(new ManageOrderLifecycle.CashPayment(UUID.randomUUID(), Instant.now())));
        when(inventory.issue(eq(tenant), eq(order), eq(reservation), any())).thenReturn(stockId);
        jdbc.execute("ALTER TABLE outbox_events ADD CONSTRAINT reject_test_event CHECK (aggregate_id <> '" + order + "')");
        try {
            assertThrows(DataIntegrityViolationException.class,
                    () -> cashCheckout.execute(tenant, ACTOR, order, "cash", new BigDecimal("25000.00"), null));
            assertEquals("PAID_PENDING_STOCK", orderStatus(tenant, order));
            assertEquals(0, completionEvents(tenant, order));
            assertTrue(findOrder.history(tenant, ACTOR, false, order).orElseThrow().stream()
                    .noneMatch(entry -> "COMPLETE_ORDER".equals(entry.action())));
        } finally {
            jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT reject_test_event");
        }
        cashCheckout.execute(tenant, ACTOR, order, "cash", new BigDecimal("25000.00"), null);
        verify(payment).collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(), any(), eq("VND"), any(), any());
        assertEquals("COMPLETED", orderStatus(tenant, order));
        assertEquals(1, completionEvents(tenant, order));
    }

    private UUID reserve(UUID tenant, UUID order) {
        UUID reservation = UUID.randomUUID();
        when(inventory.reserve(eq(tenant), eq(order), any(), any())).thenReturn(Optional.of(reservation));
        lifecycle.confirm(tenant, ACTOR, order);
        return reservation;
    }

    @Test
    void demonstratesCashSaleThroughHttpApiWithSafeStockRetry() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID reservation = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        String authorization = "Bearer sales-demo";
        when(auth.authenticate(authorization, null)).thenReturn(new AuthProfileClient.Profile(ACTOR, tenant,
                Set.of("sales.order.create", "sales.order.read.own"), false, false));
        when(auth.authenticate("Bearer other-tenant", null)).thenReturn(new AuthProfileClient.Profile(
                UUID.randomUUID(), UUID.randomUUID(), Set.of("sales.order.read.all"), false, false));
        when(catalog.findActive(tenant, productId)).thenReturn(Optional.of(product("12500")));
        var mvc = MockMvcBuilders.webAppContextSetup(web).build();

        String orderPath = mvc.perform(post("/api/orders").header("Authorization", authorization)
                        .header("Idempotency-Key", "demo-create"))
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
        UUID orderId = UUID.fromString(orderPath.substring(orderPath.lastIndexOf('/') + 1));
        mvc.perform(post(orderPath + "/items").header("Authorization", authorization)
                        .contentType("application/json").content("""
                                {"productId":"%s","quantity":1}
                                """.formatted(productId)))
                .andExpect(status().isNoContent());
        mvc.perform(patch(orderPath + "/items/{productId}", productId).header("Authorization", authorization)
                        .contentType("application/json").content("{\"quantity\":2}"))
                .andExpect(status().isNoContent());
        mvc.perform(get(orderPath).header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.totalAmount").value(25000))
                .andExpect(jsonPath("$.items[0].unitPrice").value(12500));

        when(inventory.reserve(eq(tenant), eq(orderId), any(),
                argThat(lines -> lines.size() == 1 && productId.equals(lines.getFirst().productId())
                        && new BigDecimal("2.000").equals(lines.getFirst().quantity()))))
                .thenReturn(Optional.of(reservation));
        mvc.perform(post(orderPath + "/confirm").header("Authorization", authorization))
                .andExpect(status().isNoContent());
        mvc.perform(get(orderPath).header("Authorization", authorization))
                .andExpect(jsonPath("$.status").value("AWAITING_PAYMENT"));

        when(payment.collectCash(eq(tenant), eq(orderId), eq(ACTOR), eq(reservation), any(),
                eq(new BigDecimal("25000.00")), eq("VND"), any(), any()))
                .thenReturn(Optional.of(new ManageOrderLifecycle.CashPayment(paymentId, Instant.now())));
        when(inventory.issue(eq(tenant), eq(orderId), eq(reservation), any()))
                .thenThrow(new ManageOrderLifecycle.Unavailable("Stock outcome unknown")).thenReturn(UUID.randomUUID());
        var cash = post(orderPath + "/payments/cash").header("Authorization", authorization)
                .header("Idempotency-Key", "demo-cash").contentType("application/json")
                .content("{\"cashReceived\":25000}");
        mvc.perform(cash).andExpect(status().isServiceUnavailable());
        mvc.perform(get(orderPath).header("Authorization", authorization))
                .andExpect(jsonPath("$.status").value("PAID_PENDING_STOCK"));
        mvc.perform(get(orderPath + "/receipt").header("Authorization", authorization))
                .andExpect(status().isNotFound());

        mvc.perform(cash).andExpect(status().isNoContent());
        mvc.perform(cash).andExpect(status().isNoContent());
        mvc.perform(get(orderPath + "/receipt").header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value(paymentId.toString()))
                .andExpect(jsonPath("$.totalAmount").value(25000))
                .andExpect(jsonPath("$.items[0].quantity").value(2));
        mvc.perform(get(orderPath + "/receipt").header("Authorization", "Bearer other-tenant"))
                .andExpect(status().isNotFound());
        mvc.perform(get(orderPath + "/history").header("Authorization", authorization))
                .andExpect(status().isOk()).andExpect(jsonPath("$[5].action").value("COMPLETE_ORDER"));
        verify(payment).collectCash(eq(tenant), eq(orderId), eq(ACTOR), eq(reservation), any(),
                eq(new BigDecimal("25000.00")), eq("VND"), any(), any());
        assertEquals(1, completionEvents(tenant, orderId));
    }

    @Test
    void managesDiscountOnlyWithPermissionOnDraftsInTheSameTenant() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID manager = UUID.randomUUID();
        UUID product = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, product);
        String authorization = "Bearer discount-manager";
        when(auth.authenticate(authorization, null)).thenReturn(new AuthProfileClient.Profile(manager, tenant,
                Set.of("sales.discount.manage"), false, false));
        allowOrderList("Bearer cashier", tenant, "sales.order.create");
        allowOrderList("Bearer other-tenant", UUID.randomUUID(), "sales.discount.manage");
        var mvc = MockMvcBuilders.webAppContextSetup(web).build();
        String endpoint = "/api/orders/{orderId}/items/{productId}/discount";

        mvc.perform(put(endpoint, order, product).header("Authorization", "Bearer cashier")
                        .contentType("application/json").content("{\"amount\":5000}"))
                .andExpect(status().isForbidden());
        mvc.perform(put(endpoint, order, product).header("Authorization", "Bearer other-tenant")
                        .contentType("application/json").content("{\"amount\":5000}"))
                .andExpect(status().isNotFound());
        mvc.perform(put(endpoint, order, UUID.randomUUID()).header("Authorization", authorization)
                        .contentType("application/json").content("{\"amount\":5000}"))
                .andExpect(status().isNotFound());
        for (String amount : List.of("null", "-1", "1.001", "25000.01", "1e100")) {
            mvc.perform(put(endpoint, order, product).header("Authorization", authorization)
                            .contentType("application/json").content("{\"amount\":" + amount + "}"))
                    .andExpect(status().isBadRequest());
        }

        for (String amount : List.of("25000", "25000.000", "0")) {
            mvc.perform(put(endpoint, order, product).header("Authorization", authorization)
                            .contentType("application/json").content("{\"amount\":" + amount + "}"))
                    .andExpect(status().isNoContent());
            assertEquals(new BigDecimal(amount).setScale(2),
                    findOrder.execute(tenant, ACTOR, false, order).orElseThrow().discountAmount());
        }
        assertEquals(List.of("0.00 -> 25000.00", "25000.00 -> 0.00"), jdbc.queryForList("""
                SELECT concat(details ->> 'previous_discount_amount', ' -> ', details ->> 'discount_amount')
                FROM order_history
                WHERE order_id = ? AND actor_user_id = ? AND action = 'SET_ITEM_DISCOUNT'
                ORDER BY (details ->> 'discount_amount')::numeric DESC
                """, String.class, order, manager));
        assertEquals(new BigDecimal("25000.00"),
                findOrder.execute(tenant, ACTOR, false, order).orElseThrow().totalAmount());

        reserve(tenant, order);
        mvc.perform(put(endpoint, order, product).header("Authorization", authorization)
                        .contentType("application/json").content("{\"amount\":5000}"))
                .andExpect(status().isConflict());
    }

    @Test
    void exposesSavedDiscountAndCollectsOnlyTheServerCalculatedNetTotal() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID product = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, product);
        String authorization = "Bearer discounted-order";
        when(auth.authenticate(authorization, null)).thenReturn(new AuthProfileClient.Profile(ACTOR, tenant,
                Set.of("sales.order.create", "sales.order.read.own", "sales.discount.manage"), false, false));
        var mvc = MockMvcBuilders.webAppContextSetup(web).build();

        mvc.perform(put("/api/orders/{orderId}/items/{productId}/discount", order, product)
                        .header("Authorization", authorization).contentType("application/json")
                        .content("{\"amount\":5000}"))
                .andExpect(status().isNoContent());
        editDraftOrder.changeQuantity(tenant, ACTOR, order, product, new BigDecimal("3"));
        assertThrows(EditDraftOrder.Conflict.class,
                () -> editDraftOrder.changeQuantity(tenant, ACTOR, order, product, new BigDecimal("0.1")));

        mvc.perform(get("/api/orders/{orderId}", order).header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grossAmount").value(37500))
                .andExpect(jsonPath("$.discountAmount").value(5000))
                .andExpect(jsonPath("$.totalAmount").value(32500))
                .andExpect(jsonPath("$.items[0].grossAmount").value(37500))
                .andExpect(jsonPath("$.items[0].discountAmount").value(5000))
                .andExpect(jsonPath("$.items[0].totalAmount").value(32500));

        UUID reservation = reserve(tenant, order);
        when(payment.collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(),
                eq(new BigDecimal("32500.00")), eq("VND"), eq(new BigDecimal("50000.00")), any()))
                .thenReturn(Optional.of(new ManageOrderLifecycle.CashPayment(UUID.randomUUID(), Instant.now())));
        when(inventory.issue(eq(tenant), eq(order), eq(reservation), any())).thenReturn(UUID.randomUUID());
        mvc.perform(post("/api/orders/{orderId}/payments/cash", order).header("Authorization", authorization)
                        .header("Idempotency-Key", "discounted-cash").contentType("application/json")
                        .content("{\"cashReceived\":30000}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/orders/{orderId}/payments/cash", order).header("Authorization", authorization)
                        .header("Idempotency-Key", "discounted-cash").contentType("application/json")
                        .content("{\"cashReceived\":50000,\"totalAmount\":1}"))
                .andExpect(status().isNoContent());
        verify(payment).collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(),
                eq(new BigDecimal("32500.00")), eq("VND"), eq(new BigDecimal("50000.00")), any());
        mvc.perform(post("/api/orders/{orderId}/payments/cash", order).header("Authorization", authorization)
                        .header("Idempotency-Key", "discounted-cash").contentType("application/json")
                        .content("{\"cashReceived\":60000}"))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/orders/{orderId}/receipt", order).header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grossAmount").value(37500))
                .andExpect(jsonPath("$.discountAmount").value(5000))
                .andExpect(jsonPath("$.totalAmount").value(32500))
                .andExpect(jsonPath("$.cashReceived").value(50000))
                .andExpect(jsonPath("$.cashChange").value(17500))
                .andExpect(jsonPath("$.items[0].discountAmount").value(5000));
    }

    @Test
    void spreadsTheOrderDiscountOverLinesAndCollectsTheNetTotal() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, first);
        when(catalog.findActive(tenant, second)).thenReturn(Optional.of(product("10000")));
        editDraftOrder.add(tenant, ACTOR, order, second, BigDecimal.ONE);
        editDraftOrder.setDiscount(tenant, ACTOR, order, first, new BigDecimal("5000"));
        String manager = "Bearer order-discount-manager";
        when(auth.authenticate(manager, null)).thenReturn(new AuthProfileClient.Profile(ACTOR, tenant,
                Set.of("sales.order.create", "sales.order.read.own", "sales.discount.manage"), false, false));
        allowOrderList("Bearer order-discount-cashier", tenant, "sales.order.create");
        var mvc = MockMvcBuilders.webAppContextSetup(web).build();
        String endpoint = "/api/orders/{orderId}/discount";

        mvc.perform(put(endpoint, order).header("Authorization", "Bearer order-discount-cashier")
                        .contentType("application/json").content("{\"type\":\"PERCENT\",\"value\":10}"))
                .andExpect(status().isForbidden());
        for (String body : List.of("{\"type\":\"FIXED\",\"value\":10}", "{\"type\":\"PERCENT\",\"value\":100.01}",
                "{\"type\":\"AMOUNT\",\"value\":-1}", "{\"type\":\"AMOUNT\",\"value\":1.001}",
                "{\"type\":\"AMOUNT\"}")) {
            mvc.perform(put(endpoint, order).header("Authorization", manager).contentType("application/json")
                    .content(body)).andExpect(status().isBadRequest());
        }

        // 25000 - 5000 line discount + 10000 = 30000 after line discounts; 10% = 3000 split 2000 / 1000.
        mvc.perform(put(endpoint, order).header("Authorization", manager).contentType("application/json")
                        .content("{\"type\":\"PERCENT\",\"value\":10}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/orders/{orderId}", order).header("Authorization", manager))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grossAmount").value(35000))
                .andExpect(jsonPath("$.lineDiscountAmount").value(5000))
                .andExpect(jsonPath("$.orderDiscountType").value("PERCENT"))
                .andExpect(jsonPath("$.orderDiscountValue").value(10))
                .andExpect(jsonPath("$.orderDiscountAmount").value(3000))
                .andExpect(jsonPath("$.discountAmount").value(8000))
                .andExpect(jsonPath("$.totalAmount").value(27000));
        assertEquals(List.of("2000.00/18000.00", "1000.00/9000.00"), lineShares(tenant, order, first, second));

        // A line change spreads the discount again: 20000 + 20000 -> 4000 split 2000 / 2000.
        editDraftOrder.changeQuantity(tenant, ACTOR, order, second, new BigDecimal("2"));
        assertEquals(List.of("2000.00/18000.00", "2000.00/18000.00"), lineShares(tenant, order, first, second));
        assertEquals(new BigDecimal("36000.00"), findOrder.execute(tenant, ACTOR, false, order).orElseThrow().totalAmount());

        mvc.perform(put(endpoint, order).header("Authorization", manager).contentType("application/json")
                        .content("{\"type\":\"AMOUNT\",\"value\":40000.01}"))
                .andExpect(status().isConflict());
        editDraftOrder.setOrderDiscount(tenant, ACTOR, order, "AMOUNT", new BigDecimal("25000"));
        assertThrows(EditDraftOrder.Conflict.class, () -> editDraftOrder.remove(tenant, ACTOR, order, second));
        assertEquals(2, findOrder.execute(tenant, ACTOR, false, order).orElseThrow().items().size());

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(endpoint, order)
                        .header("Authorization", manager))
                .andExpect(status().isNoContent());
        var cleared = findOrder.execute(tenant, ACTOR, false, order).orElseThrow();
        assertEquals(new BigDecimal("5000.00"), cleared.discountAmount());
        assertEquals(null, cleared.orderDiscountType());
        assertEquals(List.of("0.00/20000.00", "0.00/20000.00"), lineShares(tenant, order, first, second));

        editDraftOrder.setOrderDiscount(tenant, ACTOR, order, "PERCENT", new BigDecimal("10"));
        // Rejected changes (409) roll back and leave no history.
        assertEquals(List.of("SET_ORDER_DISCOUNT 0.00 -> 3000.00", "SET_ORDER_DISCOUNT 4000.00 -> 25000.00",
                        "CLEAR_ORDER_DISCOUNT 25000.00 -> 0.00", "SET_ORDER_DISCOUNT 0.00 -> 4000.00"),
                jdbc.queryForList("""
                        SELECT concat(action, ' ', details ->> 'previous_discount_amount', ' -> ', details ->> 'discount_amount')
                        FROM order_history WHERE order_id = ? AND action LIKE '%ORDER_DISCOUNT'
                        ORDER BY occurred_at, history_id
                        """, String.class, order));

        UUID reservation = reserve(tenant, order);
        mvc.perform(put(endpoint, order).header("Authorization", manager).contentType("application/json")
                        .content("{\"type\":\"PERCENT\",\"value\":5}"))
                .andExpect(status().isConflict());
        BigDecimal total = new BigDecimal("36000.00");
        when(payment.collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(), eq(total), eq("VND"), any(), any()))
                .thenReturn(Optional.of(new ManageOrderLifecycle.CashPayment(UUID.randomUUID(), Instant.now())));
        when(inventory.issue(eq(tenant), eq(order), eq(reservation), any())).thenReturn(UUID.randomUUID());
        cashCheckout.execute(tenant, ACTOR, order, "order-discount-cash", new BigDecimal("40000"), null);
        verify(payment).collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(), eq(total), eq("VND"), any(), any());
        assertEquals(Boolean.TRUE, jdbc.queryForObject("""
                SELECT (payload ->> 'total_amount')::numeric = 36000
                  AND (SELECT SUM((item ->> 'line_total_amount')::numeric) FROM jsonb_array_elements(payload -> 'items') item) = 36000
                FROM outbox_events WHERE tenant_id = ? AND aggregate_id = ? AND event_type = 'OrderCompleted'
                """, Boolean.class, tenant, order));
    }

    private List<String> lineShares(UUID tenant, UUID order, UUID first, UUID second) {
        return List.of(first, second).stream().map(product -> jdbc.queryForObject("""
                SELECT concat(order_discount_share, '/', line_total_amount) FROM order_items
                WHERE tenant_id = ? AND order_id = ? AND product_id = ?
                """, String.class, tenant, order, product)).toList();
    }

    @Test
    void keepsZeroTotalConsistentAcrossOrderReceiptAndReportingEvent() {
        UUID tenant = UUID.randomUUID();
        UUID product = UUID.randomUUID();
        UUID order = orderWithProduct(tenant, product);
        editDraftOrder.setDiscount(tenant, ACTOR, order, product, new BigDecimal("25000.00"));
        BigDecimal zero = new BigDecimal("0.00");
        var filters = new FindOrder.Filters(null, null, null, null, 0, 20);
        assertEquals(zero, findOrder.list(tenant, ACTOR, false, filters).items().getFirst().totalAmount());

        UUID reservation = reserve(tenant, order);
        UUID paymentId = UUID.randomUUID();
        when(payment.collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(), eq(zero), eq("VND"), any(), any()))
                .thenReturn(Optional.of(new ManageOrderLifecycle.CashPayment(paymentId, Instant.now())));
        when(inventory.issue(eq(tenant), eq(order), eq(reservation), any())).thenReturn(UUID.randomUUID());
        cashCheckout.execute(tenant, ACTOR, order, "zero-total", zero, null);
        cashCheckout.execute(tenant, ACTOR, order, "zero-total", zero, null);

        verify(payment).collectCash(eq(tenant), eq(order), eq(ACTOR), eq(reservation), any(), eq(zero), eq("VND"), any(), any());
        var receipt = findOrder.receipt(tenant, ACTOR, false, order).orElseThrow();
        assertEquals(paymentId, receipt.paymentId());
        assertEquals(zero, receipt.totalAmount());
        assertEquals(new BigDecimal("25000.00"), receipt.discountAmount());
        assertEquals(zero, receipt.items().getFirst().totalAmount());
        assertEquals(1, completionEvents(tenant, order));
        assertEquals(Boolean.TRUE, jdbc.queryForObject("""
                SELECT (payload ->> 'total_amount')::numeric = 0
                  AND (payload -> 'items' -> 0 ->> 'line_total_amount')::numeric = 0
                FROM outbox_events WHERE tenant_id = ? AND aggregate_id = ? AND event_type = 'OrderCompleted'
                """, Boolean.class, tenant, order));
    }

    @Test
    void refreshesDraftTotalsAndFilteredListsAfterCancellation() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID order = createDraftOrder.execute(tenant, ACTOR, "refresh").orderId();
        allowOrderList("Bearer own", tenant, "sales.order.read.own");
        var mvc = MockMvcBuilders.webAppContextSetup(web).build();
        var drafts = get("/api/orders").header("Authorization", "Bearer own").param("status", "DRAFT");
        mvc.perform(drafts).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].orderId").value(order.toString()))
                .andExpect(jsonPath("$.items[0].totalAmount").value(0));

        when(catalog.findActive(tenant, productId)).thenReturn(Optional.of(product("25000")));
        editDraftOrder.add(tenant, ACTOR, order, productId, new BigDecimal("2"));
        editDraftOrder.setDiscount(tenant, ACTOR, order, productId, new BigDecimal("5000"));
        mvc.perform(drafts).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].grossAmount").value(50000))
                .andExpect(jsonPath("$.items[0].discountAmount").value(5000))
                .andExpect(jsonPath("$.items[0].totalAmount").value(45000))
                .andExpect(jsonPath("$.items[0].updatedAt").isNotEmpty());

        lifecycle.cancel(tenant, ACTOR, order, "Duplicate order");
        mvc.perform(drafts).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/orders").header("Authorization", "Bearer own").param("status", "CANCELLED"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].orderId").value(order.toString()))
                .andExpect(jsonPath("$.items[0].cancellationReason").doesNotExist());
        mvc.perform(get("/api/orders/{id}", order).header("Authorization", "Bearer own"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.updatedAt").isNotEmpty())
                .andExpect(jsonPath("$.cancelledAt").isNotEmpty())
                .andExpect(jsonPath("$.cancellationReason").value("Duplicate order"));
        allowOrderList("Bearer outside", UUID.randomUUID(), "sales.order.read.all");
        mvc.perform(get("/api/orders/{id}", order).header("Authorization", "Bearer outside"))
                .andExpect(status().isNotFound());
    }

    @Test
    void listsOrdersByTenantAndReadPermission() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID colleague = UUID.randomUUID();
        UUID olderOwnOrder = listOrder(tenant, ACTOR, "POS-OWN", "DRAFT", "2026-12-13T09:00:00Z");
        UUID newerColleagueOrder = listOrder(tenant, colleague, "POS-TEAM", "DRAFT", "2026-12-13T10:00:00Z");
        UUID otherTenant = UUID.randomUUID();
        listOrder(otherTenant, ACTOR, "POS-OUTSIDE", "DRAFT", "2026-12-13T11:00:00Z");
        allowOrderList("Bearer own", tenant, "sales.order.read.own");
        allowOrderList("Bearer all", tenant, "sales.order.read.all");
        allowOrderList("Bearer create", tenant, "sales.order.create");
        var mvc = MockMvcBuilders.webAppContextSetup(web).build();

        mvc.perform(get("/api/orders").header("Authorization", "Bearer own")
                        .param("tenantId", otherTenant.toString()).param("createdBy", colleague.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].orderId").value(olderOwnOrder.toString()))
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get("/api/orders").header("Authorization", "Bearer all"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].orderId").value(newerColleagueOrder.toString()))
                .andExpect(jsonPath("$.items[1].orderId").value(olderOwnOrder.toString()));
        mvc.perform(get("/api/orders").header("Authorization", "Bearer create"))
                .andExpect(status().isForbidden());
    }

    @Test
    void combinesOrderNumberStatusAndDateFilters() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID expected = listOrder(tenant, ACTOR, "POS-100", "AWAITING_PAYMENT", "2026-12-13T09:00:00Z");
        listOrder(tenant, ACTOR, "POS-101", "AWAITING_PAYMENT", "2026-12-13T10:00:00Z");
        listOrder(tenant, ACTOR, "POS-102", "AWAITING_PAYMENT", "2026-12-13T08:59:59Z");
        listOrder(tenant, ACTOR, "POS-103", "DRAFT", "2026-12-13T09:30:00Z");
        listOrder(tenant, ACTOR, "POS-200", "AWAITING_PAYMENT", "2026-12-13T09:30:00Z");
        allowOrderList("Bearer own", tenant, "sales.order.read.own");
        var mvc = MockMvcBuilders.webAppContextSetup(web).build();

        mvc.perform(get("/api/orders").header("Authorization", "Bearer own")
                        .param("orderNumber", "pos-10").param("status", "AWAITING_PAYMENT")
                        .param("createdFrom", "2026-12-13T16:00:00+07:00")
                        .param("createdTo", "2026-12-13T10:00:00Z"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].orderId").value(expected.toString()));
        mvc.perform(get("/api/orders").header("Authorization", "Bearer own").param("orderNumber", "POS-%"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void paginatesTiedTimestampsAndRejectsInvalidFilters() throws Exception {
        UUID tenant = UUID.randomUUID();
        String sameTime = "2026-12-13T09:00:00Z";
        String firstId = listOrder(tenant, ACTOR, "POS-1", "DRAFT", sameTime).toString();
        String secondId = listOrder(tenant, ACTOR, "POS-2", "DRAFT", sameTime).toString();
        List<String> sortedIds = Stream.of(firstId, secondId).sorted(Comparator.reverseOrder()).toList();
        allowOrderList("Bearer own", tenant, "sales.order.read.own");
        var mvc = MockMvcBuilders.webAppContextSetup(web).build();

        mvc.perform(get("/api/orders").header("Authorization", "Bearer own").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.items[0].orderId").value(sortedIds.getFirst()))
                .andExpect(jsonPath("$.hasNext").value(true));
        mvc.perform(get("/api/orders").header("Authorization", "Bearer own").param("page", "1").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.items[0].orderId").value(sortedIds.getLast()))
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get("/api/orders").header("Authorization", "Bearer own").param("page", "2").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get("/api/orders").header("Authorization", "Bearer own").param("size", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/orders").header("Authorization", "Bearer own").param("page", "-1"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/orders").header("Authorization", "Bearer own").param("status", "UNKNOWN"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/orders").header("Authorization", "Bearer own")
                        .param("createdFrom", sameTime).param("createdTo", sameTime))
                .andExpect(status().isBadRequest());
    }

    private UUID listOrder(UUID tenant, UUID actor, String orderNumber, String status, String createdAt) {
        UUID order = createDraftOrder.execute(tenant, actor, orderNumber).orderId();
        jdbc.update("UPDATE orders SET order_number = ?, status = ?, created_at = ? WHERE order_id = ?",
                orderNumber, status, OffsetDateTime.parse(createdAt), order);
        return order;
    }

    private void allowOrderList(String authorization, UUID tenant, String permission) {
        when(auth.authenticate(authorization, null)).thenReturn(new AuthProfileClient.Profile(
                ACTOR, tenant, Set.of(permission), false, false));
    }

    private int completionEvents(UUID tenant, UUID order) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM outbox_events WHERE tenant_id = ? AND aggregate_id = ?
                    AND event_type = 'OrderCompleted' AND status = 'PENDING'
                """, Integer.class, tenant, order);
    }

    private String orderStatus(UUID tenant, UUID order) {
        return findOrder.execute(tenant, ACTOR, false, order).orElseThrow().status();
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
