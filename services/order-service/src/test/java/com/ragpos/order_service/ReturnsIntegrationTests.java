package com.ragpos.order_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.jayway.jsonpath.JsonPath;
import com.ragpos.common.security.AuthenticationFilter;
import com.ragpos.order_service.adapter.out.client.StubServer;
import com.ragpos.order_service.application.command.ManageOrderLifecycle;
import com.ragpos.order_service.application.command.ManageReturns;
import com.ragpos.order_service.application.query.ReturnView;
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

/** Returns (T15) against real Postgres, with the real RefundHttpClient pointed at a stub Payment. */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "SALES_TEST_JDBC_URL", matches = ".+")
class ReturnsIntegrationTests {

    private static final String SCHEMA = "sales_ret_" + UUID.randomUUID().toString().replace("-", "");
    private static final UUID ACTOR = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final String JWT_SECRET = "order-test-jwt-secret-0123456789abcdef";
    private static final String INTERNAL = "order-test-internal-secret";

    private static final StubServer PAYMENT = stub();
    /** Idempotency-Key to refundId, like Payment's replay. */
    private static final Map<String, UUID> REFUND_KEYS = new ConcurrentHashMap<>();
    private static volatile int refundHttpStatus = 201;
    private static volatile String refundState = "SUCCEEDED";

    static {
        PAYMENT.router = call -> {
            if (refundHttpStatus == 409) {
                return new StubServer.Reply(409, """
                        {"status":409,"errorCode":"REFUND_EXCEEDS_CAPTURED","message":"x","fieldErrors":{},
                         "timestamp":"2026-12-17T00:00:00Z"}""");
            }
            if (refundHttpStatus != 201) {
                return new StubServer.Reply(refundHttpStatus, "{}");
            }
            UUID id = REFUND_KEYS.computeIfAbsent(call.headers().getFirst("Idempotency-Key"), any -> UUID.randomUUID());
            return new StubServer.Reply(201, "{\"refundId\":\"%s\",\"status\":\"%s\"}".formatted(id, refundState));
        };
    }

    @Autowired ManageReturns returns;
    @Autowired ManageReturns.Store store;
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
        sales.execute(java.nio.file.Files.readString(sql.resolve("05_sales_order_discount.sql")));
        sales.execute(java.nio.file.Files.readString(sql.resolve("05_sales_payment_methods.sql")));
        registry.add("spring.datasource.url", () -> database(SCHEMA).getURL());
        registry.add("spring.datasource.username", () -> database(SCHEMA).getUser());
        registry.add("spring.datasource.password", () -> database(SCHEMA).getPassword());
        registry.add("order.returns.payment-url", PAYMENT::url);
    }

    @AfterAll
    static void cleanUp() {
        new JdbcTemplate(database(null)).execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        PAYMENT.close();
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(web).addFilters(ragposAuthenticationFilter.getFilter()).build();
        refundHttpStatus = 201;
        refundState = "SUCCEEDED";
    }

    @Test
    void failedRefundStillAllowsReceivingStockInDetailAndList() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = completedOrder(tenant, "3", "60.00");
        UUID a = item(order, 0);
        UUID ret = create(tenant, order, "k-fail-refund", a, "2");

        refundHttpStatus = 409;
        approve(tenant, ret).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.refundStatus").value("FAILED"))
                .andExpect(jsonPath("$.canReceiveStock").value(true));

        mvc.perform(get("/api/returns/{id}", ret).header("Authorization", bearer(tenant, "inventory.return.receive")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refundStatus").value("FAILED"))
                .andExpect(jsonPath("$.canReceiveStock").value(true));

        mvc.perform(get("/api/returns").param("orderId", order.toString())
                        .header("Authorization", bearer(tenant, "inventory.return.receive")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].returnId").value(ret.toString()))
                .andExpect(jsonPath("$.items[0].refundStatus").value("FAILED"))
                .andExpect(jsonPath("$.items[0].canReceiveStock").value(true));

        internalGet(tenant, ret).andExpect(status().isOk())
                .andExpect(jsonPath("$.refundStatus").value("FAILED"))
                .andExpect(jsonPath("$.canReceiveStock").value(true));

        receiveAll(tenant, ret);
        mvc.perform(get("/api/returns/{id}", ret).header("Authorization", bearer(tenant, "inventory.return.receive")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refundStatus").value("FAILED"))
                .andExpect(jsonPath("$.stockReturnStatus").value("RECEIVED"))
                .andExpect(jsonPath("$.canReceiveStock").value(false));
    }

    @Test
    void incidentReplayPreservesReturnAndRejectsForeignTenant() throws Exception {
        UUID tenant=UUID.randomUUID(), order=completedOrder(tenant,"3","100.00","2","50.00");
        UUID id=create(tenant,order,"incident",item(order,0),"2");
        assertEquals(false,returns.get(tenant,id).canReceiveStock());
        approve(tenant,id).andExpect(jsonPath("$.canReceiveStock").value(true));
        var before=returns.get(tenant,id);
        UUID event=UUID.randomUUID();
        var body=new ReturnView.Incident(UUID.randomUUID(),id,order,
                UUID.randomUUID(),UUID.randomUUID(),before.items().getFirst().productId(),"WRONG_QUANTITY",
                "Nhận sai",UUID.randomUUID(),java.time.Instant.now());
        store.discrepancy(tenant,event,body);
        store.discrepancy(tenant,event,body);
        org.junit.jupiter.api.Assertions.assertThrows(com.ragpos.common.web.DomainException.class,
                () -> store.discrepancy(UUID.randomUUID(),event,body));
        var after=returns.get(tenant,id);
        assertEquals(1,after.incidents().size());
        assertEquals(before.items(),after.items());
        assertEquals(before.refundAmount(),after.refundAmount());
        receiveAll(tenant,id);
        assertEquals(false,returns.get(tenant,id).canReceiveStock());
    }

    @org.junit.jupiter.api.Test
    void cumulativeQuantitiesProratedRefundsAndOrderStatus() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = completedOrder(tenant, "3", "100.00", "2", "50.00");
        UUID a = item(order, 0);
        UUID b = item(order, 1);

        // R1: 1 of 3 -> 100 * 1/3 = 33.33; Payment answers SUCCEEDED, goods still to come
        UUID r1 = create(tenant, order, "k1", a, "1");
        int paymentCalls = PAYMENT.calls.size();
        approve(tenant, r1).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSING"))
                .andExpect(jsonPath("$.refundStatus").value("SUCCEEDED"));
        money("33.33", returns.get(tenant, r1).refundAmount());
        assertEquals("RETURN_PROCESSING", orderStatus(order));
        StubServer.Call refund = PAYMENT.calls.get(paymentCalls);
        assertEquals("POST /internal/refunds", refund.method() + " " + refund.uri());
        assertEquals("return:" + r1, refund.headers().getFirst("Idempotency-Key"));
        assertEquals(tenant.toString(), refund.headers().getFirst("X-Tenant-Id"));
        assertEquals(ACTOR.toString(), refund.headers().getFirst("X-Actor-User-Id"));
        assertEquals(INTERNAL, refund.headers().getFirst("X-Internal-Token"));
        assertEquals(33.33, ((Number) JsonPath.read(refund.body(), "$.amount")).doubleValue());
        assertEquals(order.toString(), JsonPath.read(refund.body(), "$.orderId"));
        assertEquals(a.toString(), JsonPath.read(refund.body(), "$.items[0].orderItemId"));
        // no refundMethod on create means cash back
        assertEquals("CASH", JsonPath.read(refund.body(), "$.refundMethod"));
        assertEquals("CASH", returns.get(tenant, r1).refundMethod());

        receiveAll(tenant, r1);
        assertEquals("COMPLETED", returns.get(tenant, r1).status());
        assertEquals("PARTIALLY_RETURNED", orderStatus(order));

        // R2 requested for 2 ties up the rest of line A: another 1 exceeds what is left (409)
        UUID r2 = create(tenant, order, "k2", a, "2");
        createRequest(tenant, order, "k3", a, "1").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("RETURN_EXCEEDS_SOLD"));
        reject(tenant, r2).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
        reject(tenant, r2).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("RETURN_ALREADY_DECIDED"));
        approve(tenant, r2).andExpect(status().isConflict());
        assertEquals("PARTIALLY_RETURNED", orderStatus(order));
        createRequest(tenant, order, "k4", a, "3").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("RETURN_EXCEEDS_SOLD"));

        // R3: another 1 of A -> 33.33; R4: last 1 of A takes the remainder 33.34, all of B = 50.00
        UUID r3 = create(tenant, order, "k5", a, "1");
        approve(tenant, r3).andExpect(status().isOk());
        money("33.33", returns.get(tenant, r3).refundAmount());
        UUID r4 = createReturn(tenant, order, "k6", """
                [{"orderItemId":"%s","quantity":1},{"orderItemId":"%s","quantity":2}]""".formatted(a, b))
                .andExpect(status().isCreated()).andReturnId();
        approve(tenant, r4).andExpect(status().isOk());
        ReturnView v4 = returns.get(tenant, r4);
        money("83.34", v4.refundAmount());
        money("33.34", v4.items().stream().filter(i -> i.orderItemId().equals(a)).findFirst().orElseThrow()
                .approvedRefundAmount());
        BigDecimal lineA = jdbc.queryForObject("""
                SELECT SUM(ri.approved_refund_amount) FROM return_items ri JOIN return_requests r USING (return_id)
                WHERE ri.order_item_id = ? AND r.status <> 'REJECTED'""", BigDecimal.class, a);
        money("100.00", lineA);
        assertEquals("RETURN_PROCESSING", orderStatus(order));

        receiveAll(tenant, r3);
        assertEquals("RETURN_PROCESSING", orderStatus(order)); // R4 still open
        receiveAll(tenant, r4);
        assertEquals("RETURNED", orderStatus(order));
        createRequest(tenant, order, "k7", b, "1").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("ORDER_NOT_RETURNABLE"));
    }

    @Test
    void completesOnlyWhenRefundAndGoodsAreBothBackAndCallbacksAreIdempotent() throws Exception {
        refundState = "PENDING"; // asynchronous provider: the result comes later via refund-result
        UUID tenant = UUID.randomUUID();
        UUID order = completedOrder(tenant, "4", "80.00");
        UUID a = item(order, 0);
        UUID ret = create(tenant, order, "k1", a, "2");
        approve(tenant, ret).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.refundStatus").value("PENDING"));
        UUID refundId = returns.get(tenant, ret).refundId();
        assertNotNull(refundId);
        assertEquals("RETURN_PROCESSING", orderStatus(order));
        UUID returnItem = returns.get(tenant, ret).items().getFirst().returnItemId();

        // goods: cumulative, replays and smaller numbers change nothing, more than approved is 409
        stockReceived(tenant, ret, returnItem, "1").andExpect(status().isOk())
                .andExpect(jsonPath("$.stockReturnStatus").value("PARTIAL"))
                .andExpect(jsonPath("$.status").value("APPROVED"));
        int history = history(order, "RETURN_STOCK_RECEIVED");
        stockReceived(tenant, ret, returnItem, "1").andExpect(status().isOk());
        stockReceived(tenant, ret, returnItem, "0").andExpect(status().isOk());
        assertEquals(history, history(order, "RETURN_STOCK_RECEIVED"));
        stockReceived(tenant, ret, returnItem, "3").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("RECEIVED_EXCEEDS_APPROVED"));
        stockReceived(tenant, ret, returnItem, "2").andExpect(status().isOk())
                .andExpect(jsonPath("$.stockReturnStatus").value("RECEIVED"))
                .andExpect(jsonPath("$.status").value("APPROVED")); // money not back yet
        assertEquals("RETURN_PROCESSING", orderStatus(order));

        // money: mismatched refund id is refused, SUCCEEDED completes, replay is a no-op
        refundResult(tenant, ret, UUID.randomUUID(), "SUCCEEDED").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("REFUND_MISMATCH"));
        refundResult(tenant, ret, refundId, "SUCCEEDED").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.refundStatus").value("SUCCEEDED"));
        int results = history(order, "RETURN_REFUND_RESULT");
        refundResult(tenant, ret, refundId, "SUCCEEDED").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
        refundResult(tenant, ret, refundId, "FAILED").andExpect(status().isOk())
                .andExpect(jsonPath("$.refundStatus").value("SUCCEEDED"));
        assertEquals(results, history(order, "RETURN_REFUND_RESULT"));
        assertEquals("PARTIALLY_RETURNED", orderStatus(order));
        BigDecimal refunded = returns.get(tenant, ret).items().getFirst().refundedQuantity();
        assertEquals(0, new BigDecimal("2").compareTo(refunded));
    }

    @Test
    void unreachablePaymentLeavesRefundPendingForRetryWithTheSameKey() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID order = completedOrder(tenant, "2", "30.00");
        UUID ret = create(tenant, order, "k1", item(order, 0), "1");

        refundHttpStatus = 503;
        approve(tenant, ret).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.refundStatus").value("PENDING"));
        assertNull(returns.get(tenant, ret).refundId());
        assertTrue(store.pendingRefunds(500, 0).contains(new ManageReturns.PendingRefund(tenant, ret)));

        refundHttpStatus = 201;
        int before = PAYMENT.calls.size();
        mvc.perform(post("/api/returns/{id}/refund/retry", ret).header("Authorization", bearer(tenant, "sales.return.approve")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.refundStatus").value("SUCCEEDED"))
                .andExpect(jsonPath("$.status").value("PROCESSING"));
        assertEquals("return:" + ret, PAYMENT.calls.get(before).headers().getFirst("Idempotency-Key"));
        assertTrue(store.pendingRefunds(500, 0).stream().noneMatch(p -> p.returnId().equals(ret)));
        // settled: retry is a no-op and Payment is not called again
        int settled = PAYMENT.calls.size();
        mvc.perform(post("/api/returns/{id}/refund/retry", ret).header("Authorization", bearer(tenant, "sales.return.approve")))
                .andExpect(status().isOk());
        assertEquals(settled, PAYMENT.calls.size());

        // Payment's definitive refusal: FAILED with the error code on the approve response
        UUID other = create(tenant, order, "k2", item(order, 0), "1");
        refundHttpStatus = 409;
        approve(tenant, other).andExpect(status().isOk()).andExpect(jsonPath("$.refundStatus").value("FAILED"))
                .andExpect(jsonPath("$.refundErrorCode").value("REFUND_EXCEEDS_CAPTURED"))
                .andExpect(jsonPath("$.status").value("APPROVED"));
    }

    @Test
    void tenantIsolationIdempotentCreateAndTheInventoryContract() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        UUID order = completedOrder(tenant, "5", "50.00");
        UUID a = item(order, 0);

        UUID ret = create(tenant, order, "same", a, "2");
        assertEquals(ret, create(tenant, order, "same", a, "2")); // replay
        createRequest(tenant, order, "same", a, "1").andExpect(status().isConflict()); // key reused, other body
        createRequest(tenant, order, null, a, "1").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REQUIRED"));
        createRequest(tenant, order, "k-x", UUID.randomUUID(), "1").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("RETURN_ITEM_NOT_IN_ORDER"));
        createRequest(tenant, order, "k-y", a, "0.5").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_QUANTITY"));

        // another tenant sees nothing
        createRequest(stranger, order, "k1", a, "1").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("ORDER_NOT_FOUND"));
        mvc.perform(get("/api/returns/{id}", ret).header("Authorization", bearer(stranger, "sales.return.create")))
                .andExpect(status().isNotFound());
        approve(stranger, ret).andExpect(status().isNotFound());
        internalGet(stranger, ret).andExpect(status().isNotFound());
        stockReceived(stranger, ret, UUID.randomUUID(), "1").andExpect(status().isNotFound());
        mvc.perform(get("/api/returns").param("orderId", order.toString())
                        .header("Authorization", bearer(stranger, "sales.return.create")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get("/api/returns").param("orderId", order.toString())
                        .header("Authorization", bearer(tenant, "sales.return.create")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].returnId").value(ret.toString()));

        // Inventory cannot receive before approval
        UUID returnItem = returns.get(tenant, ret).items().getFirst().returnItemId();
        stockReceived(tenant, ret, returnItem, "1").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("RETURN_NOT_APPROVED"));

        // GET /internal/returns/{id} as Inventory reads it (10 §4.1)
        approve(tenant, ret).andExpect(status().isOk());
        internalGet(tenant, ret).andExpect(status().isOk())
                .andExpect(jsonPath("$.returnId").value(ret.toString()))
                .andExpect(jsonPath("$.orderId").value(order.toString()))
                .andExpect(jsonPath("$.orderNumber").isString())
                .andExpect(jsonPath("$.status").value("PROCESSING"))
                .andExpect(jsonPath("$.items[0].returnItemId").value(returnItem.toString()))
                .andExpect(jsonPath("$.items[0].orderItemId").value(a.toString()))
                .andExpect(jsonPath("$.items[0].productId").isString())
                .andExpect(jsonPath("$.items[0].productName").value("Item 0"))
                .andExpect(jsonPath("$.items[0].unitCode").value("pcs"))
                .andExpect(jsonPath("$.items[0].approvedQuantity").value(2))
                .andExpect(jsonPath("$.items[0].receivedQuantity").value(0));
        // body with "lines" (Inventory sends both "items" and "lines")
        mvc.perform(internal(post("/internal/returns/{id}/stock-received", ret), tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lines\":[{\"returnItemId\":\"%s\",\"receivedQuantity\":2}],\"stockOperationId\":\"%s\"}"
                                .formatted(returnItem, UUID.randomUUID())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        assertEquals("PARTIALLY_RETURNED", orderStatus(order));
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    /** A COMPLETED order straight in the database; pairs of (quantity, line total), one product per line. */
    private UUID completedOrder(UUID tenant, String... quantityAndTotal) {
        UUID order = UUID.randomUUID();
        BigDecimal gross = BigDecimal.ZERO;
        for (int i = 1; i < quantityAndTotal.length; i += 2) {
            gross = gross.add(new BigDecimal(quantityAndTotal[i]));
        }
        jdbc.update("""
                INSERT INTO orders (order_id, tenant_id, order_number, created_by, status, gross_amount, discount_amount,
                    currency, payment_id, stock_operation_id, paid_at, completed_at)
                VALUES (?, ?, ?, ?, 'COMPLETED', ?, 0, 'VND', ?, ?, now(), now())""",
                order, tenant, "ORD-" + order.toString().substring(0, 8), ACTOR, gross, UUID.randomUUID(), UUID.randomUUID());
        for (int i = 0; i < quantityAndTotal.length; i += 2) {
            BigDecimal quantity = new BigDecimal(quantityAndTotal[i]);
            BigDecimal total = new BigDecimal(quantityAndTotal[i + 1]);
            jdbc.update("""
                    INSERT INTO order_items (order_item_id, tenant_id, order_id, product_id, sku_snapshot,
                        product_name_snapshot, unit_snapshot, quantity_scale_snapshot, quantity, unit_price,
                        gross_line_amount, line_discount_amount, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, 'pcs', 0, ?, ?, ?, 0, now() + make_interval(secs => ?))""",
                    UUID.randomUUID(), tenant, order, UUID.randomUUID(), "SKU-" + i, "Item " + (i / 2), quantity,
                    total.divide(quantity, 2, java.math.RoundingMode.HALF_UP), total, i);
        }
        return order;
    }

    private UUID item(UUID order, int index) {
        return jdbc.queryForList("SELECT order_item_id FROM order_items WHERE order_id = ? ORDER BY created_at",
                UUID.class, order).get(index);
    }

    private UUID create(UUID tenant, UUID order, String key, UUID orderItem, String quantity) throws Exception {
        return new Result(createRequest(tenant, order, key, orderItem, quantity).andExpect(status().isCreated()))
                .andReturnId();
    }

    private ResultActions createRequest(UUID tenant, UUID order, String key, UUID orderItem, String quantity)
            throws Exception {
        return createReturn(tenant, order, key, "[{\"orderItemId\":\"%s\",\"quantity\":%s}]".formatted(orderItem, quantity))
                .actions;
    }

    private Result createReturn(UUID tenant, UUID order, String key, String lines) throws Exception {
        var request = post("/api/returns").header("Authorization", bearer(tenant, "sales.return.create"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"orderId\":\"%s\",\"reason\":\"Hàng lỗi\",\"lines\":%s}".formatted(order, lines));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return new Result(mvc.perform(request));
    }

    private ResultActions approve(UUID tenant, UUID ret) throws Exception {
        return mvc.perform(post("/api/returns/{id}/approve", ret).header("Authorization", bearer(tenant, "sales.return.approve")));
    }

    private ResultActions reject(UUID tenant, UUID ret) throws Exception {
        return mvc.perform(post("/api/returns/{id}/reject", ret).header("Authorization", bearer(tenant, "sales.return.approve"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Quá hạn đổi trả\"}"));
    }

    private void receiveAll(UUID tenant, UUID ret) throws Exception {
        for (ReturnView.Item item : returns.get(tenant, ret).items()) {
            stockReceived(tenant, ret, item.returnItemId(), item.approvedQuantity().toPlainString())
                    .andExpect(status().isOk());
        }
        assertEquals("RECEIVED", returns.get(tenant, ret).stockReturnStatus());
    }

    private ResultActions stockReceived(UUID tenant, UUID ret, UUID returnItem, String quantity) throws Exception {
        String line = "[{\"returnItemId\":\"%s\",\"receivedQuantity\":%s}]".formatted(returnItem, quantity);
        return mvc.perform(internal(post("/internal/returns/{id}/stock-received", ret), tenant)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":%s,\"lines\":%s,\"stockOperationId\":\"%s\"}".formatted(line, line, UUID.randomUUID())));
    }

    private ResultActions refundResult(UUID tenant, UUID ret, UUID refundId, String state) throws Exception {
        return mvc.perform(internal(post("/internal/returns/{id}/refund-result", ret), tenant)
                .header("X-Source-Service", "payment-service").contentType(MediaType.APPLICATION_JSON)
                .content("{\"refundId\":\"%s\",\"status\":\"%s\"}".formatted(refundId, state)));
    }

    private ResultActions internalGet(UUID tenant, UUID ret) throws Exception {
        return mvc.perform(internal(get("/internal/returns/{id}", ret), tenant));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder internal(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, UUID tenant) {
        return request.header("X-Internal-Token", INTERNAL).header("X-Tenant-Id", tenant.toString())
                .header("X-Source-Service", "inventory-service");
    }

    private String orderStatus(UUID order) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE order_id = ?", String.class, order);
    }

    private int history(UUID order, String action) {
        return jdbc.queryForObject("SELECT count(*) FROM order_history WHERE order_id = ? AND action = ?",
                Integer.class, order, action);
    }

    private static void money(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    private static String bearer(UUID tenant, String permission) {
        return "Bearer " + Jwts.builder().issuer("ragpos-auth").subject("u")
                .issuedAt(Date.from(Instant.now())).expiration(Date.from(Instant.now().plusSeconds(60)))
                .claim("user_id", ACTOR.toString()).claim("tenant_id", tenant.toString())
                .claim("role", "MANAGER").claim("permissions", List.of(permission))
                .claim("sid", UUID.randomUUID().toString())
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

    private record Result(ResultActions actions) {
        Result andExpect(org.springframework.test.web.servlet.ResultMatcher matcher) throws Exception {
            actions.andExpect(matcher);
            return this;
        }

        UUID andReturnId() throws Exception {
            String id = JsonPath.read(actions.andReturn().getResponse().getContentAsString(), "$.returnId");
            return UUID.fromString(id);
        }
    }
}
