package com.ragpos.order_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.ragpos.common.security.AuthenticationFilter;
import com.ragpos.order_service.adapter.in.scheduler.PendingStockRetryScheduler;
import com.ragpos.order_service.adapter.out.client.StubServer;
import com.ragpos.order_service.adapter.out.client.InventoryContractFixture;
import com.ragpos.order_service.application.command.CompleteCashOrder;
import com.ragpos.order_service.application.command.CreateDraftOrder;
import com.ragpos.order_service.application.command.EditDraftOrder;
import com.ragpos.order_service.application.command.ManageOrderLifecycle;
import com.ragpos.order_service.application.command.QrCheckout;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * QR checkout against real Postgres with the real Inventory and Payment HTTP clients pointed at stub servers.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "SALES_TEST_JDBC_URL", matches = ".+")
class QrCheckoutIntegrationTests {

    private static final String SCHEMA = "sales_qr_" + UUID.randomUUID().toString().replace("-", "");
    private static final UUID ACTOR = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final String JWT_SECRET = "order-test-jwt-secret-0123456789abcdef";
    private static final String INTERNAL = "order-test-internal-secret";

    private static final StubServer INVENTORY = stub();
    private static final StubServer PRODUCT = stub();
    private static final StubServer PAYMENT = stub();
    /** Idempotency-Key to paymentId, and paymentId to its current status. */
    private static final Map<String, UUID> PAYMENT_KEYS = new ConcurrentHashMap<>();
    private static final Map<UUID, String> PAYMENT_STATUS = new ConcurrentHashMap<>();
    private static final Map<UUID, UUID> STOCK_OPERATIONS = new ConcurrentHashMap<>();
    private static volatile int commitStatus = 200;
    private static volatile int guaranteeStatus = 200;

    static {
        INVENTORY.router = call -> {
            String[] parts = call.uri().split("/");
            if (call.uri().endsWith("/release")) {
                return new StubServer.Reply(200, "{\"reservationId\":\"" + parts[parts.length - 2] + "\",\"status\":\"RELEASED\"}");
            }
            if (call.uri().endsWith("/issue")) {
                if (commitStatus != 200) {
                    return new StubServer.Reply(commitStatus, "{\"errorCode\":\"DOWN\"}");
                }
                UUID reservation = UUID.fromString(parts[parts.length - 2]);
                UUID stockOperation = STOCK_OPERATIONS.computeIfAbsent(reservation, any -> UUID.randomUUID());
                return InventoryContractFixture.issue(call, reservation, stockOperation);
            }
            if (call.uri().endsWith("/guarantee")) {
                return guaranteeStatus == 200 ? new StubServer.Reply(200, "{\"guaranteed\":true}")
                        : new StubServer.Reply(guaranteeStatus, "{\"errorCode\":\"RESERVATION_NOT_ACTIVE\"}");
            }
            if (call.uri().endsWith("/late-payment-alert")) {
                return new StubServer.Reply(202, "{}");
            }
            if ("GET".equals(call.method())) {
                return new StubServer.Reply(404, "{}");
            }
            return InventoryContractFixture.reserve(call, UUID.randomUUID());
        };
        PRODUCT.router = call -> new StubServer.Reply(200, """
                {"tenantId":"%s","productId":"%s","sku":"SKU-Q","productName":"Coffee","unitCode":"cup","quantityScale":0,
                 "sellingPrice":20000.00,"currency":"VND","status":"ACTIVE"}"""
                .formatted(call.uri().substring(call.uri().indexOf("tenantId=") + "tenantId=".length()),
                        call.uri().substring("/internal/products/".length(), "/internal/products/".length() + 36)));
        PAYMENT.router = call -> {
            if ("POST".equals(call.method()) && call.uri().equals("/internal/qr-payments")) {
                UUID id = PAYMENT_KEYS.computeIfAbsent(call.headers().getFirst("Idempotency-Key"), any -> {
                    UUID created = UUID.randomUUID();
                    PAYMENT_STATUS.put(created, "PENDING");
                    return created;
                });
                return new StubServer.Reply(201, view(id));
            }
            String[] parts = call.uri().split("/");
            if (call.uri().endsWith("/expire")) {
                UUID id = UUID.fromString(parts[parts.length - 2]);
                if (!PAYMENT_STATUS.get(id).equals("PENDING") && !PAYMENT_STATUS.get(id).equals("EXPIRED")) {
                    return new StubServer.Reply(409, "{\"errorCode\":\"PAYMENT_NOT_PENDING\"}");
                }
                PAYMENT_STATUS.put(id, "EXPIRED");
                return new StubServer.Reply(200, view(id));
            }
            return new StubServer.Reply(200, view(UUID.fromString(parts[parts.length - 1])));
        };
    }

    @Autowired CreateDraftOrder createDraftOrder;
    @Autowired EditDraftOrder editDraftOrder;
    @Autowired ManageOrderLifecycle lifecycle;
    @Autowired QrCheckout checkout;
    @Autowired CompleteCashOrder cash;
    @Autowired QrCheckout.Store store;
    @Autowired JdbcTemplate jdbc;
    @Autowired WebApplicationContext web;
    @Autowired FilterRegistrationBean<AuthenticationFilter> ragposAuthenticationFilter;
    @MockitoBean ManageOrderLifecycle.Payment cashPayment;

    private MockMvc mvc;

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
        registry.add("order.qr.payment-url", PAYMENT::url);
    }

    @AfterAll
    static void cleanUp() {
        new JdbcTemplate(database(null)).execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        INVENTORY.close();
        PRODUCT.close();
        PAYMENT.close();
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(web).addFilters(ragposAuthenticationFilter.getFilter()).build();
        commitStatus = 200;
        guaranteeStatus = 200;
    }

    @Test
    void createsQrAfterGuaranteeingTheHoldAndRecordsTheAttemptForPaymentState() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = awaitingOrder(tenant);
        UUID reservation = jdbc.queryForObject("SELECT reservation_id FROM orders WHERE order_id = ?", UUID.class, order);
        int inventoryBefore = INVENTORY.calls.size();
        int paymentBefore = PAYMENT.calls.size();

        createQr(tenant, order, "key-1").andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.qrPayload").value("000201-QR"))
                .andExpect(jsonPath("$.expiresAt").exists());

        var guarantee = INVENTORY.calls.get(inventoryBefore);
        assertEquals("POST /internal/inventory/reservations/" + reservation + "/guarantee",
                guarantee.method() + " " + guarantee.uri());
        assertEquals(INTERNAL, guarantee.headers().getFirst("X-Internal-Token"));
        var create = PAYMENT.calls.get(paymentBefore);
        Map<String, Object> op = jdbc.queryForMap("""
                SELECT operation_id, request_key, status, result_data ->> 'payment_id' AS payment_id,
                       result_data ->> 'expires_at' AS expires_at
                FROM operation_requests WHERE tenant_id = ? AND operation_type = 'QR_CHECKOUT'""", tenant);
        assertEquals(order.toString(), op.get("request_key"));
        assertEquals("PROCESSING", op.get("status"));
        assertEquals(op.get("operation_id").toString(), create.headers().getFirst("Idempotency-Key"));
        assertEquals(tenant.toString(), create.headers().getFirst("X-Tenant-Id"));
        assertEquals(INTERNAL, create.headers().getFirst("X-Internal-Token"));
        assertTrue(create.body().contains("\"amount\":40000"), create.body());
        assertTrue(create.body().contains(reservation.toString()), create.body());
        UUID payment = UUID.fromString((String) op.get("payment_id"));
        Instant.parse((String) op.get("expires_at"));
        expectPaymentState(tenant, order, "PENDING", payment);

        // same key, or another key while the QR is live: the same QR, no second create
        long creates = paymentCreates();
        createQr(tenant, order, "key-1").andExpect(jsonPath("$.paymentId").value(payment.toString()));
        createQr(tenant, order, "key-2").andExpect(jsonPath("$.paymentId").value(payment.toString()));
        assertEquals(creates, paymentCreates());
        assertEquals(1, attempts(tenant));
    }

    @Test
    void pendingQrDoesNotLeaveCashInFlightOrBlockAnotherQrAfterCancellation() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = awaitingOrder(tenant);
        createdQr(tenant, order);
        var conflict = assertThrows(ManageOrderLifecycle.Conflict.class,
                () -> cash.execute(tenant, ACTOR, order, "cash", new BigDecimal("40000")));
        assertEquals("PAYMENT_PENDING", conflict.getMessage());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM operation_requests WHERE tenant_id = ? "
                + "AND operation_type = 'CASH_CHECKOUT'", Integer.class, tenant));
        checkout.cancel(tenant, ACTOR, order);
        createQr(tenant, order, "next").andExpect(status().isCreated());
    }

    @Test
    void qrIsRefusedWhileACashCheckoutIsProcessing() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = awaitingOrder(tenant);
        jdbc.update("""
                INSERT INTO operation_requests (tenant_id, operation_type, request_key, request_hash, status)
                VALUES (?, 'CASH_CHECKOUT', ?, 'h', 'PROCESSING')""", tenant, order.toString());
        long creates = paymentCreates();

        createQr(tenant, order, "cash-race").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("CASH_CHECKOUT_PENDING"));
        assertEquals(creates, paymentCreates());
        assertEquals(0, attempts(tenant));
    }

    @Test
    void qrNeedsAnOrderAwaitingPaymentAndAnActiveHold() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID draft = orderWithProduct(tenant);
        createQr(tenant, draft, "draft").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("ORDER_NOT_PAYABLE"));
        createQr(tenant, draft, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REQUIRED"));

        UUID order = awaitingOrder(tenant);
        guaranteeStatus = 409;
        createQr(tenant, order, "expired-hold").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("RESERVATION_NOT_ACTIVE"));
        assertEquals("FAILED", jdbc.queryForObject(
                "SELECT status FROM operation_requests WHERE operation_type = 'QR_CHECKOUT' AND request_key = ?",
                String.class, order.toString()));
        expectPaymentState(tenant, order, "NONE", null);
    }

    @Test
    void succeededCallbackCompletesTheOrderOnceEvenWhenDuplicated() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = awaitingOrder(tenant);
        UUID payment = createdQr(tenant, order);
        PAYMENT_STATUS.put(payment, "SUCCEEDED");

        callback(tenant, order, payment, "SUCCEEDED").andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("COMPLETED"));
        callback(tenant, order, payment, "SUCCEEDED").andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("COMPLETED"));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, payment_id, stock_operation_id, paid_at FROM orders WHERE order_id = ?", order);
        assertEquals("COMPLETED", row.get("status"));
        assertEquals(payment, row.get("payment_id"));
        assertEquals(1, outbox(tenant, order));
        assertEquals(1, history(order, "QR_PAYMENT_CONFIRMED"));
        assertEquals(1, history(order, "COMPLETE_ORDER"));
        assertEquals("SUCCEEDED", jdbc.queryForObject(
                "SELECT status FROM operation_requests WHERE tenant_id = ? AND operation_type = 'QR_CHECKOUT'",
                String.class, tenant));
        assertEquals(payment.toString(), jdbc.queryForObject(
                "SELECT payload ->> 'payment_id' FROM outbox_events WHERE aggregate_id = ?", String.class, order));
        expectPaymentState(tenant, order, "SUCCEEDED", payment);
    }

    @Test
    void concurrentDuplicateCallbacksWriteOneCompletion() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = awaitingOrder(tenant);
        UUID payment = createdQr(tenant, order);
        PAYMENT_STATUS.put(payment, "SUCCEEDED");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                results.add(pool.submit(() -> checkout.apply(tenant, order, payment, "SUCCEEDED", Instant.now())));
            }
            for (Future<String> result : results) {
                assertEquals("COMPLETED", result.get());
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals("COMPLETED", orderStatus(order));
        assertEquals(1, outbox(tenant, order));
        assertEquals(1, history(order, "QR_PAYMENT_CONFIRMED"));
    }

    @Test
    void failedCallbackClosesTheAttemptSoPaymentStateIsNoneAndANewQrCanBeOpened() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = awaitingOrder(tenant);
        UUID payment = checkout.create(tenant, ACTOR, order, "first").paymentId();
        PAYMENT_STATUS.put(payment, "FAILED");

        callback(tenant, order, payment, "FAILED").andExpect(jsonPath("$.outcome").value("FAILED"));
        callback(tenant, order, payment, "FAILED").andExpect(jsonPath("$.outcome").value("FAILED"));
        expectPaymentState(tenant, order, "NONE", null);
        assertEquals("AWAITING_PAYMENT", orderStatus(order));

        // the old key replays the dead QR; a new key opens attempt <orderId>:2
        createQr(tenant, order, "first").andExpect(jsonPath("$.paymentId").value(payment.toString()))
                .andExpect(jsonPath("$.status").value("FAILED"));
        createQr(tenant, order, "second").andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"));
        assertEquals("PROCESSING", jdbc.queryForObject(
                "SELECT status FROM operation_requests WHERE tenant_id = ? AND request_key = ?",
                String.class, tenant, order + ":2"));
        expectPaymentState(tenant, order, "PENDING", null);
    }

    @Test
    void unknownPaymentResultIsIgnored() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = awaitingOrder(tenant);
        callback(tenant, order, UUID.randomUUID(), "SUCCEEDED").andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("IGNORED"));
        assertEquals("AWAITING_PAYMENT", orderStatus(order));
    }

    @Test
    void schedulerRecoversAnOrderStuckInPaidPendingStock() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = awaitingOrder(tenant);
        UUID payment = createdQr(tenant, order);
        PAYMENT_STATUS.put(payment, "SUCCEEDED");
        commitStatus = 503;

        callback(tenant, order, payment, "SUCCEEDED").andExpect(jsonPath("$.outcome").value("PAID_PENDING_STOCK"));
        assertEquals("PAID_PENDING_STOCK", orderStatus(order));
        assertEquals(0, outbox(tenant, order));
        expectPaymentState(tenant, order, "SUCCEEDED", payment);

        new PendingStockRetryScheduler(checkout, store, 50, 60).run();
        assertEquals("PAID_PENDING_STOCK", orderStatus(order));

        commitStatus = 200;
        new PendingStockRetryScheduler(checkout, store, 50, 60).run();
        assertEquals("COMPLETED", orderStatus(order));
        assertEquals(1, outbox(tenant, order));
        new PendingStockRetryScheduler(checkout, store, 50, 60).run();
        assertEquals(1, outbox(tenant, order));
    }

    @Test
    void schedulerPollsPaymentWhenTheCallbackWasLost() {
        UUID tenant = UUID.randomUUID();
        UUID order = awaitingOrder(tenant);
        UUID payment = createdQr(tenant, order);
        PAYMENT_STATUS.put(payment, "SUCCEEDED");
        jdbc.update("UPDATE operation_requests SET updated_at = now() - interval '5 minutes' WHERE tenant_id = ?", tenant);

        new PendingStockRetryScheduler(checkout, store, 50, 60).run();

        assertEquals("COMPLETED", orderStatus(order));
        assertEquals(1, outbox(tenant, order));
    }

    @Test
    void paymentStatusPollDrivesCompletion() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = awaitingOrder(tenant);
        UUID payment = createdQr(tenant, order);
        String token = token(tenant, ACTOR, List.of("sales.order.create"));

        mvc.perform(get("/api/orders/{id}/payment-status", order).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.orderStatus").value("AWAITING_PAYMENT"));
        PAYMENT_STATUS.put(payment, "SUCCEEDED");
        mvc.perform(get("/api/orders/{id}/payment-status", order).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.orderStatus").value("COMPLETED"))
                .andExpect(jsonPath("$.paymentId").value(payment.toString()));
        assertEquals(1, outbox(tenant, order));

        String stranger = token(tenant, UUID.randomUUID(), List.of("sales.order.read.own"));
        mvc.perform(get("/api/orders/{id}/payment-status", order).header("Authorization", "Bearer " + stranger))
                .andExpect(status().isNotFound());
        String manager = token(tenant, UUID.randomUUID(), List.of("sales.order.read.all"));
        mvc.perform(get("/api/orders/{id}/payment-status", order).header("Authorization", "Bearer " + manager))
                .andExpect(status().isOk()).andExpect(jsonPath("$.orderStatus").value("COMPLETED"));
    }

    @Test
    void cancelExpiresTheQrAndFreesTheOrder() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = awaitingOrder(tenant);
        UUID payment = createdQr(tenant, order);
        String token = token(tenant, ACTOR, List.of("sales.order.create"));

        mvc.perform(post("/api/orders/{id}/payments/qr/cancel", order).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXPIRED"));
        assertTrue(PAYMENT.calls.stream().anyMatch(c -> c.uri().equals("/internal/qr-payments/" + payment + "/expire")));
        expectPaymentState(tenant, order, "NONE", null);
        mvc.perform(post("/api/orders/{id}/payments/qr/cancel", order).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));

        UUID paid = awaitingOrder(tenant);
        UUID paidPayment = createdQr(tenant, paid);
        PAYMENT_STATUS.put(paidPayment, "SUCCEEDED");
        mvc.perform(post("/api/orders/{id}/payments/qr/cancel", paid).header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("PAYMENT_ALREADY_COLLECTED"));
        assertEquals("COMPLETED", orderStatus(paid));
    }

    @Test
    void lateSuccessOnACancelledOrderNeedsReconciliation() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = awaitingOrder(tenant);
        UUID payment = createdQr(tenant, order);
        jdbc.update("UPDATE orders SET status = 'CANCELLED', cancelled_at = now() WHERE order_id = ?", order);

        callback(tenant, order, payment, "SUCCEEDED").andExpect(jsonPath("$.outcome").value("NEEDS_RECONCILIATION"));
        assertTrue(INVENTORY.last().uri().endsWith("/late-payment-alert"));
        assertTrue(INVENTORY.last().body().contains(payment.toString()));
        assertEquals("CANCELLED", orderStatus(order));
        assertEquals("NEEDS_RECONCILIATION", jdbc.queryForObject(
                "SELECT status FROM operation_requests WHERE tenant_id = ? AND operation_type = 'QR_CHECKOUT'",
                String.class, tenant));
        assertEquals(0, outbox(tenant, order));
    }

    @Test
    void ownerCancelsPendingQrOnceAndCannotCancelPaidOrder() {
        UUID tenant = UUID.randomUUID(), owner = UUID.randomUUID();
        UUID order = awaitingOrder(tenant);
        UUID payment = createdQr(tenant, order);
        org.mockito.Mockito.when(cashPayment.closeUnpaidOrder(tenant, order, owner)).thenReturn(true);
        int before = INVENTORY.calls.size();
        assertThrows(ManageOrderLifecycle.InvalidReason.class, () -> lifecycle.cancel(tenant, owner, order, " "));
        assertThrows(ManageOrderLifecycle.NotFound.class, () -> lifecycle.cancel(UUID.randomUUID(), owner, order, "Sai"));
        assertEquals("PENDING", PAYMENT_STATUS.get(payment));
        lifecycle.cancel(tenant, owner, order, "Hủy");
        lifecycle.cancel(tenant, owner, order, "Hủy");
        assertEquals("EXPIRED", PAYMENT_STATUS.get(payment));
        assertEquals("CANCELLED", orderStatus(order));
        UUID paid = awaitingOrder(tenant);
        PAYMENT_STATUS.put(createdQr(tenant, paid), "SUCCEEDED");
        assertThrows(com.ragpos.common.web.DomainException.class, () -> lifecycle.cancel(tenant, owner, paid, "Hủy"));
        assertEquals("COMPLETED", orderStatus(paid));
        assertEquals(1, INVENTORY.calls.stream().skip(before).filter(call -> call.uri().endsWith("/release")).count());
    }

    @Test
    void revisionRequiresManualQrCancellation() {
        UUID tenant = UUID.randomUUID(), order = awaitingOrder(tenant);
        UUID payment = createdQr(tenant, order);
        assertThrows(ManageOrderLifecycle.Conflict.class, () -> lifecycle.revise(tenant, ACTOR, order));
        assertEquals("PENDING", PAYMENT_STATUS.get(payment));
        checkout.cancel(tenant, ACTOR, order);
        org.mockito.Mockito.when(cashPayment.closeUnpaidOrder(tenant, order, ACTOR)).thenReturn(true);
        assertEquals("DRAFT", orderStatus(lifecycle.revise(tenant, ACTOR, order)));
    }

    @Test
    void missingQrPaymentIdNeverReleasesStock() {
        UUID tenant = UUID.randomUUID(), order = awaitingOrder(tenant);
        createdQr(tenant, order);
        jdbc.update("UPDATE operation_requests SET result_data=NULL WHERE tenant_id=? AND operation_type='QR_CHECKOUT'", tenant);
        int before = INVENTORY.calls.size();
        assertThrows(com.ragpos.common.web.DomainException.class, () -> lifecycle.cancel(tenant, ACTOR, order, "Hủy"));
        assertEquals(before, INVENTORY.calls.size());
        assertEquals("AWAITING_PAYMENT", orderStatus(order));
    }

    private UUID createdQr(UUID tenant, UUID order) {
        return checkout.create(tenant, ACTOR, order, "k-" + UUID.randomUUID()).paymentId();
    }

    private ResultActions createQr(UUID tenant, UUID order, String key) throws Exception {
        var request = post("/api/orders/{id}/payments/qr", order)
                .header("Authorization", "Bearer " + token(tenant, ACTOR, List.of("sales.order.create")));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return mvc.perform(request);
    }

    private ResultActions callback(UUID tenant, UUID order, UUID payment, String state) throws Exception {
        return mvc.perform(post("/internal/orders/{id}/payment-result", order)
                .header("X-Internal-Token", INTERNAL).header("X-Tenant-Id", tenant.toString())
                .header("X-Source-Service", "payment-service")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentId\":\"%s\",\"status\":\"%s\",\"paidAt\":\"%s\"}"
                        .formatted(payment, state, Instant.now())));
    }

    private void expectPaymentState(UUID tenant, UUID order, String state, UUID payment) throws Exception {
        var result = mvc.perform(get("/internal/orders/{id}/payment-state", order).header("X-Internal-Token", INTERNAL)
                        .header("X-Tenant-Id", tenant.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.paymentState").value(state));
        if (payment != null) {
            result.andExpect(jsonPath("$.paymentId").value(payment.toString()));
        }
    }

    private long paymentCreates() {
        return PAYMENT.calls.stream().filter(c -> "POST".equals(c.method()) && c.uri().equals("/internal/qr-payments"))
                .count();
    }

    private int attempts(UUID tenant) {
        return jdbc.queryForObject("SELECT count(*) FROM operation_requests WHERE tenant_id = ? AND operation_type = 'QR_CHECKOUT'",
                Integer.class, tenant);
    }

    private int outbox(UUID tenant, UUID order) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM outbox_events WHERE tenant_id = ? AND aggregate_id = ? AND event_type = 'OrderCompleted'
                """, Integer.class, tenant, order);
    }

    private int history(UUID order, String action) {
        return jdbc.queryForObject("SELECT count(*) FROM order_history WHERE order_id = ? AND action = ?",
                Integer.class, order, action);
    }

    private UUID awaitingOrder(UUID tenant) {
        UUID order = orderWithProduct(tenant);
        lifecycle.confirm(tenant, ACTOR, order);
        assertEquals("AWAITING_PAYMENT", orderStatus(order));
        return order;
    }

    private UUID orderWithProduct(UUID tenant) {
        UUID order = createDraftOrder.execute(tenant, ACTOR, "qr-" + UUID.randomUUID()).orderId();
        editDraftOrder.add(tenant, ACTOR, order, UUID.randomUUID(), new BigDecimal("2"));
        return order;
    }

    private String orderStatus(UUID order) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE order_id = ?", String.class, order);
    }

    private static String view(UUID id) {
        String state = PAYMENT_STATUS.get(id);
        return """
                {"paymentId":"%s","method":"QR","status":"%s","amount":40000.00,"currency":"VND",
                 "qrPayload":"000201-QR","expiresAt":"%s","paidAt":%s}"""
                .formatted(id, state, Instant.now().plusSeconds(600),
                        "SUCCEEDED".equals(state) ? "\"" + Instant.now() + "\"" : "null");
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
