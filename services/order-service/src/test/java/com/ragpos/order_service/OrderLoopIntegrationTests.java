package com.ragpos.order_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.common.outbox.OutboxProperties;
import com.ragpos.common.outbox.OutboxRelayScheduler;
import com.ragpos.common.security.AuthenticationFilter;
import com.ragpos.order_service.adapter.out.client.StubServer;
import com.ragpos.order_service.adapter.out.client.InventoryContractFixture;
import com.ragpos.order_service.application.command.CompleteCashOrder;
import com.ragpos.order_service.application.command.CreateDraftOrder;
import com.ragpos.order_service.application.command.EditDraftOrder;
import com.ragpos.order_service.application.command.ManageOrderLifecycle;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

/**
 * Order against real Postgres with the real Inventory/Product/Customer HTTP clients pointed at stub servers:
 * reservation on confirm, ACTIVE-only catalog, customer link, report feed, payment-state, outbox relay format.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "SALES_TEST_JDBC_URL", matches = ".+")
class OrderLoopIntegrationTests {

    private static final String SCHEMA = "sales_loop_" + UUID.randomUUID().toString().replace("-", "");
    private static final UUID ACTOR = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final String JWT_SECRET = "order-test-jwt-secret-0123456789abcdef";
    private static final String INTERNAL = "order-test-internal-secret";
    private static final UUID STOCK_OPERATION = UUID.randomUUID();

    private static final StubServer INVENTORY = stub();
    private static final StubServer PRODUCT = stub();
    private static final StubServer CUSTOMER = stub();
    private static final StubServer REPORT = stub();
    private static final Map<UUID, String> PRODUCT_STATUS = new ConcurrentHashMap<>();
    private static final Map<UUID, String> CUSTOMER_STATUS = new ConcurrentHashMap<>();
    private static volatile UUID counted;
    private static volatile boolean stockAvailable = true;
    private static volatile UUID lastReservation;

    static {
        INVENTORY.router = call -> {
            if (call.uri().endsWith("/count-status")) {
                if (counted == null) return new StubServer.Reply(503, "{}");
                return new StubServer.Reply(200, call.body().replace("\"productIds\":[\"" + counted + "\"]",
                        "\"items\":[{\"productId\":\"" + counted + "\",\"isBeingCounted\":true,"
                        + "\"countSessionExpiresAt\":\"2030-01-01T00:00:00Z\",\"hasPendingNegativeAdjustment\":false}]"));
            }
            if (call.uri().endsWith("/issue")) {
                return InventoryContractFixture.issue(call, lastReservation, STOCK_OPERATION);
            }
            if (call.uri().endsWith("/release")) {
                return new StubServer.Reply(200, "{\"reservationId\":\"%s\",\"status\":\"RELEASED\"}".formatted(lastReservation));
            }
            if ("GET".equals(call.method())) {
                String order = call.uri().split("/by-order/")[1].split("\\?")[0];
                return InventoryContractFixture.active(lastReservation, order);
            }
            if (!stockAvailable) {
                return new StubServer.Reply(409, """
                        {"code":"RESERVATION_REJECTED","lineErrors":[{"code":"INSUFFICIENT_AVAILABLE"}]}
                        """);
            }
            lastReservation = UUID.randomUUID();
            return InventoryContractFixture.reserve(call, lastReservation);
        };
        PRODUCT.router = call -> {
            String path = call.uri().substring("/internal/products/".length());
            UUID id = UUID.fromString(path.substring(0, 36));
            String state = PRODUCT_STATUS.get(id);
            if (state == null) {
                return new StubServer.Reply(404, "{}");
            }
            String tenant = path.substring(path.indexOf("tenantId=") + "tenantId=".length());
            return new StubServer.Reply(200, """
                    {"tenantId":"%s","productId":"%s","sku":"SKU-1","productName":"Tea","unitCode":"box","quantityScale":3,
                     "sellingPrice":12500.00,"currency":"VND","status":"%s"}""".formatted(tenant, id, state));
        };
        CUSTOMER.router = call -> {
            UUID id = UUID.fromString(call.uri().substring("/internal/customers/".length()));
            String state = CUSTOMER_STATUS.get(id);
            return state == null ? new StubServer.Reply(404, "{}")
                    : new StubServer.Reply(200, "{\"customerId\":\"%s\",\"status\":\"%s\"}".formatted(id, state));
        };
        REPORT.respond(202, "{}");
    }

    @Autowired CreateDraftOrder createDraftOrder;
    @Autowired EditDraftOrder editDraftOrder;
    @Autowired ManageOrderLifecycle lifecycle;
    @Autowired CompleteCashOrder cashCheckout;
    @Autowired JdbcTemplate jdbc;
    @Autowired WebApplicationContext web;
    @Autowired FilterRegistrationBean<AuthenticationFilter> ragposAuthenticationFilter;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired ObjectMapper objectMapper;
    @Autowired InternalRestClientFactory clientFactory;
    @MockitoBean ManageOrderLifecycle.Payment payment;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) throws IOException {
        new JdbcTemplate(database(null)).execute("CREATE SCHEMA " + SCHEMA);
        JdbcTemplate sales = new JdbcTemplate(database(SCHEMA));
        java.nio.file.Path sql = java.nio.file.Path.of("..", "..", "infra", "postgres", "sql");
        sales.execute(java.nio.file.Files.readString(sql.resolve("common/operation_requests.sql")));
        sales.execute(java.nio.file.Files.readString(sql.resolve("common/outbox_events.sql")));
        sales.execute(java.nio.file.Files.readString(sql.resolve("05_sales.sql")));
        registry.add("spring.datasource.url", () -> database(SCHEMA).getURL());
        registry.add("spring.datasource.username", () -> database(SCHEMA).getUser());
        registry.add("spring.datasource.password", () -> database(SCHEMA).getPassword());
        registry.add("order.clients.inventory-url", INVENTORY::url);
        registry.add("ORDER_INVENTORY_CREDENTIAL", () -> "order-to-inventory-credential");
        registry.add("order.clients.product-url", PRODUCT::url);
        registry.add("order.clients.product-credential", () -> "order-to-product-credential");
        registry.add("order.clients.customer-url", CUSTOMER::url);
    }

    @AfterAll
    static void cleanUp() {
        new JdbcTemplate(database(null)).execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        INVENTORY.close();
        PRODUCT.close();
        CUSTOMER.close();
        REPORT.close();
    }

    @Test
    void confirmCreatesReservationThroughInventoryWithTheOriginalOperationId() {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant);
        stockAvailable = true;
        int before = INVENTORY.calls.size();

        lifecycle.confirm(tenant, ACTOR, order);

        var call = INVENTORY.calls.get(before);
        UUID operation = jdbc.queryForObject("""
                SELECT operation_id FROM operation_requests
                WHERE tenant_id = ? AND operation_type = 'RESERVE_ORDER' AND request_key = ?
                """, UUID.class, tenant, order.toString());
        UUID item = jdbc.queryForObject("SELECT order_item_id FROM order_items WHERE order_id = ?", UUID.class, order);
        assertEquals("POST /internal/inventory/reservations", call.method() + " " + call.uri());
        assertTrue(call.body().contains(operation.toString()), call.body());
        assertEquals(tenant.toString(), call.headers().getFirst("X-Tenant-Id"));
        assertEquals("order-to-inventory-credential", call.headers().getFirst("X-Internal-Service-Credential"));
        assertTrue(call.body().contains(item.toString()), call.body());
        assertEquals("AWAITING_PAYMENT", orderStatus(order));
        assertEquals(lastReservation, jdbc.queryForObject(
                "SELECT reservation_id FROM orders WHERE order_id = ?", UUID.class, order));
    }

    @Test
    void insufficientStockLeavesTheOrderDraft() {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant);
        stockAvailable = false;
        try {
            assertThrows(ManageOrderLifecycle.Conflict.class, () -> lifecycle.confirm(tenant, ACTOR, order));
        } finally {
            stockAvailable = true;
        }
        assertEquals("DRAFT", orderStatus(order));
    }

    @Test
    void productCatalogAcceptsOnlyActiveProducts() {
        UUID tenant = UUID.randomUUID();
        UUID order = createDraftOrder.execute(tenant, ACTOR, "catalog-" + UUID.randomUUID()).orderId();
        UUID discontinued = UUID.randomUUID();
        UUID active = UUID.randomUUID();
        UUID missing = UUID.randomUUID();
        PRODUCT_STATUS.put(discontinued, "DISCONTINUED");
        PRODUCT_STATUS.put(active, "ACTIVE");

        assertThrows(EditDraftOrder.NotFound.class,
                () -> editDraftOrder.add(tenant, ACTOR, order, discontinued, BigDecimal.ONE));
        assertThrows(EditDraftOrder.NotFound.class,
                () -> editDraftOrder.add(tenant, ACTOR, order, missing, BigDecimal.ONE));
        counted = active;
        try {
            assertThrows(EditDraftOrder.Conflict.class,
                    () -> editDraftOrder.add(tenant, ACTOR, order, active, BigDecimal.ONE));
        } finally {
            counted = null;
        }
        editDraftOrder.add(tenant, ACTOR, order, active, new BigDecimal("2"));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM order_items WHERE order_id = ?", Integer.class, order));
        var call = PRODUCT.calls.stream().filter(c -> c.uri().contains(active.toString())).findFirst().orElseThrow();
        assertEquals("order-to-product-credential", call.headers().getFirst("X-Internal-Service-Credential"));
        assertTrue(call.uri().endsWith("tenantId=" + tenant));
    }

    @Test
    void linksAndClearsTheCustomerOnDraftOrdersOnly() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant);
        UUID customer = UUID.randomUUID();
        UUID inactive = UUID.randomUUID();
        CUSTOMER_STATUS.put(customer, "ACTIVE");
        CUSTOMER_STATUS.put(inactive, "INACTIVE");
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(web).addFilters(ragposAuthenticationFilter.getFilter()).build();
        String creator = token(tenant, ACTOR, List.of("sales.order.create", "sales.order.read.own"));
        String other = token(tenant, UUID.randomUUID(), List.of("sales.order.create", "sales.order.read.own"));
        String path = "/api/orders/" + order + "/customer";

        mvc.perform(put(path).header("Authorization", "Bearer " + creator).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":\"" + customer + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.customerId").value(customer.toString()));
        assertEquals(customer, jdbc.queryForObject("SELECT customer_id FROM orders WHERE order_id = ?", UUID.class, order));
        mvc.perform(get(path).header("Authorization", "Bearer " + creator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.customerId").value(customer.toString()));
        // same value again: no extra history
        mvc.perform(put(path).header("Authorization", "Bearer " + creator).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":\"" + customer + "\"}")).andExpect(status().isOk());
        assertEquals(1, customerHistory(order));

        mvc.perform(put(path).header("Authorization", "Bearer " + creator).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("CUSTOMER_NOT_FOUND"));
        mvc.perform(put(path).header("Authorization", "Bearer " + creator).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":\"" + inactive + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("CUSTOMER_INACTIVE"));
        mvc.perform(put(path).header("Authorization", "Bearer " + other).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":\"" + customer + "\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("ORDER_NOT_FOUND"));
        mvc.perform(get(path).header("Authorization", "Bearer " + other)).andExpect(status().isNotFound());

        mvc.perform(put(path).header("Authorization", "Bearer " + creator).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":null}")).andExpect(status().isOk());
        assertEquals(null, jdbc.queryForObject("SELECT customer_id FROM orders WHERE order_id = ?", UUID.class, order));
        assertEquals(2, customerHistory(order));
        assertEquals("DRAFT", jdbc.queryForObject("""
                SELECT new_status FROM order_history WHERE order_id = ? AND action = 'CUSTOMER_SET'
                ORDER BY occurred_at DESC LIMIT 1""", String.class, order));

        lifecycle.confirm(tenant, ACTOR, order);
        mvc.perform(put(path).header("Authorization", "Bearer " + creator).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":\"" + customer + "\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("ORDER_NOT_DRAFT"));
    }

    @Test
    void completedFeedIsFilteredBySincePagedAndTenantScoped() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID first = completedOrder(tenant, "2026-12-01T10:00:00Z");
        UUID second = completedOrder(tenant, "2026-12-02T10:00:00Z");
        UUID third = completedOrder(tenant, "2026-12-03T10:00:00Z");
        completedOrder(UUID.randomUUID(), "2026-12-02T10:00:00Z");
        orderWithProduct(tenant); // draft: never in the feed
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(web).addFilters(ragposAuthenticationFilter.getFilter()).build();

        mvc.perform(get("/internal/orders/completed").header("X-Internal-Token", INTERNAL)
                        .header("X-Source-Service", "report-service")
                        .header("X-Tenant-Id", tenant.toString()).param("since", "2026-12-02T00:00:00Z")
                        .param("page", "0").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].orderId").value(second.toString()))
                .andExpect(jsonPath("$.items[0].tenantId").value(tenant.toString()))
                .andExpect(jsonPath("$.items[0].completedAt").value("2026-12-02T10:00:00Z"))
                .andExpect(jsonPath("$.items[0].currency").value("VND"))
                .andExpect(jsonPath("$.items[0].totalAmount").value(25000.0))
                .andExpect(jsonPath("$.items[0].items[0].sku").value("SKU-1"))
                .andExpect(jsonPath("$.items[0].items[0].productName").value("Tea"))
                .andExpect(jsonPath("$.items[0].items[0].unit").value("box"))
                .andExpect(jsonPath("$.items[0].items[0].lineTotalAmount").value(25000.0))
                .andExpect(jsonPath("$.items[0].items[0].orderItemId").exists());
        mvc.perform(get("/internal/orders/completed").header("X-Internal-Token", INTERNAL)
                        .header("X-Source-Service", "report-service")
                        .header("X-Tenant-Id", tenant.toString()).param("since", "2026-12-02T00:00:00Z")
                        .param("page", "1").param("size", "1"))
                .andExpect(jsonPath("$.items[0].orderId").value(third.toString()));
        mvc.perform(get("/internal/orders/completed").header("X-Internal-Token", INTERNAL)
                        .header("X-Source-Service", "report-service")
                        .header("X-Tenant-Id", tenant.toString()).param("page", "0").param("size", "200"))
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].orderId").value(first.toString()))
                .andExpect(jsonPath("$.totalPages").value(1));
        mvc.perform(get("/internal/orders/completed").header("X-Internal-Token", INTERNAL)
                        .header("X-Source-Service", "report-service")
                        .header("X-Tenant-Id", tenant.toString()).param("size", "501"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void paymentStateKeepsUnconfirmedQrPendingUntilPaymentConfirmsFailure() throws Exception {
        UUID tenant = UUID.randomUUID();
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(web).addFilters(ragposAuthenticationFilter.getFilter()).build();
        UUID payment = UUID.randomUUID();

        UUID plain = awaitingOrder(tenant);
        expectState(mvc, tenant, plain, "AWAITING_PAYMENT", "NONE");

        UUID liveQr = awaitingOrder(tenant);
        operation(tenant, liveQr, "QR_CHECKOUT", liveQr.toString(), "PROCESSING",
                "{\"payment_id\":\"%s\",\"expires_at\":\"%s\"}".formatted(payment, Instant.now().plusSeconds(300)));
        mvc.perform(get("/internal/orders/{id}/payment-state", liveQr).header("X-Internal-Token", INTERNAL)
                        .header("X-Tenant-Id", tenant.toString()))
                .andExpect(jsonPath("$.paymentState").value("PENDING"))
                .andExpect(jsonPath("$.paymentId").value(payment.toString()));

        UUID noExpiry = awaitingOrder(tenant);
        operation(tenant, noExpiry, "QR_CHECKOUT", noExpiry + ":1", "PROCESSING", "{}");
        expectState(mvc, tenant, noExpiry, "AWAITING_PAYMENT", "PENDING");

        UUID lapsedQr = awaitingOrder(tenant);
        operation(tenant, lapsedQr, "QR_CHECKOUT", lapsedQr.toString(), "PROCESSING",
                "{\"expires_at\":\"%s\"}".formatted(Instant.now().minusSeconds(60)));
        expectState(mvc, tenant, lapsedQr, "AWAITING_PAYMENT", "PENDING");
        UUID disputed = awaitingOrder(tenant);
        operation(tenant, disputed, "QR_CHECKOUT", disputed.toString(), "NEEDS_RECONCILIATION", "{}");
        expectState(mvc, tenant, disputed, "AWAITING_PAYMENT", "PENDING");

        UUID failedQr = awaitingOrder(tenant);
        operation(tenant, failedQr, "QR_CHECKOUT", failedQr.toString(), "FAILED", "{}");
        expectState(mvc, tenant, failedQr, "AWAITING_PAYMENT", "NONE");

        UUID cashInFlight = awaitingOrder(tenant);
        operation(tenant, cashInFlight, "CASH_CHECKOUT", cashInFlight.toString(), "PROCESSING", "{}");
        expectState(mvc, tenant, cashInFlight, "AWAITING_PAYMENT", "PENDING");

        UUID paid = awaitingOrder(tenant);
        jdbc.update("UPDATE orders SET status = 'PAID_PENDING_STOCK', payment_id = ?, paid_at = now() WHERE order_id = ?",
                payment, paid);
        mvc.perform(get("/internal/orders/{id}/payment-state", paid).header("X-Internal-Token", INTERNAL)
                        .header("X-Tenant-Id", tenant.toString()))
                .andExpect(jsonPath("$.paymentState").value("SUCCEEDED"))
                .andExpect(jsonPath("$.paymentId").value(payment.toString()))
                .andExpect(jsonPath("$.orderStatus").value("PAID_PENDING_STOCK"));

        UUID qrCollected = awaitingOrder(tenant);
        operation(tenant, qrCollected, "QR_CHECKOUT", qrCollected.toString(), "SUCCEEDED",
                "{\"payment_id\":\"%s\"}".formatted(payment));
        expectState(mvc, tenant, qrCollected, "AWAITING_PAYMENT", "SUCCEEDED");

        mvc.perform(get("/internal/orders/{id}/payment-state", UUID.randomUUID()).header("X-Internal-Token", INTERNAL)
                .header("X-Tenant-Id", tenant.toString())).andExpect(status().isNotFound());
        mvc.perform(get("/internal/orders/{id}/payment-state", plain).header("X-Internal-Token", INTERNAL)
                .header("X-Tenant-Id", UUID.randomUUID().toString())).andExpect(status().isNotFound());
    }

    @Test
    void orderOutboxRowsAreDeliverableByTheCommonRelay() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = orderWithProduct(tenant);
        stockAvailable = true;
        lifecycle.confirm(tenant, ACTOR, order);
        when(payment.collectCash(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(new ManageOrderLifecycle.CashPayment(UUID.randomUUID(), Instant.now())));

        cashCheckout.execute(tenant, ACTOR, order, "relay-key", new BigDecimal("30000"));
        assertEquals("COMPLETED", orderStatus(order));
        assertEquals(STOCK_OPERATION, jdbc.queryForObject(
                "SELECT stock_operation_id FROM orders WHERE order_id = ?", UUID.class, order));

        OutboxProperties properties = new OutboxProperties();
        properties.setTargetUrl(REPORT.url() + "/internal/events");
        properties.setSourceService("order-service");
        new OutboxRelayScheduler(jdbc, new TransactionTemplate(transactionManager), properties, objectMapper,
                clientFactory).relayPending();

        var delivered = REPORT.calls.stream().filter(c -> c.body().contains(order.toString())).findFirst().orElseThrow();
        assertEquals(tenant.toString(), delivered.headers().getFirst("X-Tenant-Id"));
        assertEquals(INTERNAL, delivered.headers().getFirst("X-Internal-Token"));
        var envelope = objectMapper.readTree(delivered.body());
        assertEquals("OrderCompleted", envelope.get("eventType").asString());
        assertEquals("order-service", envelope.get("sourceService").asString());
        assertEquals("Order", envelope.get("aggregateType").asString());
        assertEquals(order.toString(), envelope.get("payload").get("order_id").asString());
        assertEquals("PUBLISHED", jdbc.queryForObject("""
                SELECT status FROM outbox_events WHERE tenant_id = ? AND aggregate_id = ?""", String.class, tenant, order));
    }

    private void expectState(MockMvc mvc, UUID tenant, UUID order, String orderStatus, String state) throws Exception {
        mvc.perform(get("/internal/orders/{id}/payment-state", order).header("X-Internal-Token", INTERNAL)
                        .header("X-Tenant-Id", tenant.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(order.toString()))
                .andExpect(jsonPath("$.orderStatus").value(orderStatus))
                .andExpect(jsonPath("$.paymentState").value(state));
    }

    private void operation(UUID tenant, UUID order, String type, String key, String status, String result) {
        jdbc.update("""
                INSERT INTO operation_requests (tenant_id, operation_type, request_key, request_hash, status, result_data)
                VALUES (?, ?, ?, 'hash', ?, ?::jsonb)""", tenant, type, key, status, result);
        assertNotNull(order);
    }

    private UUID awaitingOrder(UUID tenant) {
        UUID order = orderWithProduct(tenant);
        jdbc.update("UPDATE orders SET status = 'AWAITING_PAYMENT', reservation_id = ? WHERE order_id = ?",
                UUID.randomUUID(), order);
        return order;
    }

    private UUID completedOrder(UUID tenant, String completedAt) {
        UUID order = orderWithProduct(tenant);
        jdbc.update("""
                UPDATE orders SET status = 'COMPLETED', payment_id = ?, stock_operation_id = ?, reservation_id = ?,
                    paid_at = ?, completed_at = ? WHERE order_id = ?""", UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), OffsetDateTime.parse(completedAt), OffsetDateTime.parse(completedAt), order);
        return order;
    }

    private UUID orderWithProduct(UUID tenant) {
        UUID product = UUID.randomUUID();
        PRODUCT_STATUS.put(product, "ACTIVE");
        UUID order = createDraftOrder.execute(tenant, ACTOR, "loop-" + UUID.randomUUID()).orderId();
        editDraftOrder.add(tenant, ACTOR, order, product, new BigDecimal("2"));
        return order;
    }

    private String orderStatus(UUID order) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE order_id = ?", String.class, order);
    }

    private int customerHistory(UUID order) {
        return jdbc.queryForObject("SELECT count(*) FROM order_history WHERE order_id = ? AND action = 'CUSTOMER_SET'",
                Integer.class, order);
    }

    private static String token(UUID tenant, UUID user, List<String> permissions) {
        return Jwts.builder().issuer("ragpos-auth").subject("u")
                .issuedAt(Date.from(Instant.now())).expiration(Date.from(Instant.now().plusSeconds(60)))
                .claim("user_id", user.toString()).claim("tenant_id", tenant.toString())
                .claim("role", "CASHIER").claim("permissions", permissions).claim("sid", UUID.randomUUID().toString())
                .signWith(Keys.hmacShaKeyFor(JWT_SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256).compact();
    }

    private static StubServer stub() {
        try {
            return new StubServer();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static PGSimpleDataSource database(String schema) {
        PGSimpleDataSource database = new PGSimpleDataSource();
        database.setURL(System.getenv("SALES_TEST_JDBC_URL"));
        if (schema != null) {
            database.setCurrentSchema(schema);
        }
        return database;
    }
}
