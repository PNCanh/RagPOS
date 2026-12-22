package com.ragpos.payment_service;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.ragpos.common.web.DomainException;
import com.ragpos.payment_service.application.command.CashPayment;
import com.ragpos.payment_service.application.command.QrPayments;
import com.ragpos.payment_service.application.command.Refunds;
import com.ragpos.payment_service.application.command.Refunds.Item;
import com.ragpos.payment_service.application.command.Refunds.Request;
import com.ragpos.payment_service.application.query.RefundView;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@EnabledIfEnvironmentVariable(named = "PAYMENT_TEST_JDBC_URL", matches = ".+")
@SpringBootTest
class RefundIntegrationTests {

    private static final String SCHEMA = "payment_refund_test_" + UUID.randomUUID().toString().replace("-", "");

    @Autowired Refunds refunds;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @MockitoBean CashPayment.Inventory inventory;
    @MockitoBean QrPayments.OrderNotifier notifier;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws Exception {
        try (var connection = dataSource().getConnection(); var sql = connection.createStatement()) {
            sql.execute("CREATE SCHEMA " + SCHEMA);
            sql.execute("SET search_path TO " + SCHEMA);
            Path scripts = Path.of("../../infra/postgres/sql");
            for (String file : new String[] {"common/operation_requests.sql", "common/outbox_events.sql",
                    "06_payment.sql", "06_payment_methods.sql"}) {
                sql.execute(Files.readString(scripts.resolve(file)));
            }
        }
        var ds = dataSource();
        ds.setCurrentSchema(SCHEMA);
        registry.add("spring.datasource.url", ds::getURL);
        registry.add("spring.datasource.username", ds::getUser);
        registry.add("spring.datasource.password", ds::getPassword);
        registry.add("PAYMENT_INTERNAL_TOKEN", () -> UUID.randomUUID().toString().replace("-", ""));
    }

    @AfterAll
    static void cleanup() throws Exception {
        try (var connection = dataSource().getConnection(); var sql = connection.createStatement()) {
            sql.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        }
    }

    private static PGSimpleDataSource dataSource() {
        var source = new PGSimpleDataSource();
        source.setURL(System.getenv("PAYMENT_TEST_JDBC_URL"));
        return source;
    }

    @Test
    void overRefundIsConflictAndLeavesTheTotalsAlone() {
        Paid paid = qr("100000");
        refunds.create(paid.tenant, paid.actor, paid.request("60000", null), "return:a", "order-service");
        assertEquals("REFUND_EXCEEDS_PAYMENT", code(() ->
                refunds.create(paid.tenant, paid.actor, paid.request("40000.01", null), "return:b", "order-service")));
        assertEquals(new BigDecimal("60000.00"), paid.refunded());
        RefundView rest = refunds.create(paid.tenant, paid.actor, paid.request("40000", null), "return:c", "order-service");
        assertEquals("SUCCEEDED", rest.status());
        assertEquals("REFUNDED", paid.status());
        assertEquals("REFUND_EXCEEDS_PAYMENT", code(() ->
                refunds.create(paid.tenant, paid.actor, paid.request("1", null), "return:d", "order-service")));
    }

    @Test
    void replayWithSameKeyReturnsSameRefundAndReuseWithOtherBodyConflicts() {
        Paid paid = cash("50000");
        UUID returnId = UUID.randomUUID();
        RefundView first = refunds.create(paid.tenant, paid.actor, paid.request("10000", returnId), "return:" + returnId, "order-service");
        RefundView again = refunds.create(paid.tenant, paid.actor, paid.request("10000", returnId), "return:" + returnId, "order-service");
        assertEquals(first.refundId(), again.refundId());
        assertEquals(1, count("refunds", paid.paymentId));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE aggregate_id = ?", Integer.class, first.refundId()));
        assertEquals(new BigDecimal("10000.00"), paid.refunded());
        assertEquals("CASH", first.providerName());
        assertEquals("IDEMPOTENCY_KEY_REUSED", code(() ->
                refunds.create(paid.tenant, paid.actor, paid.request("20000", returnId), "return:" + returnId, "order-service")));
        assertEquals("REFUND_ALREADY_EXISTS", code(() ->
                refunds.create(paid.tenant, paid.actor, paid.request("10000", returnId), "other-key", "order-service")));
        assertEquals(first.refundId(), refunds.get(paid.tenant, first.refundId()).refundId());
        assertEquals("REFUND_NOT_FOUND", code(() -> refunds.get(UUID.randomUUID(), first.refundId())));
    }

    @Test
    void notCollectedCurrencyMismatchOrderMismatchAndUnknownPaymentAreRejected() {
        Paid pending = qr("30000");
        jdbc.update("UPDATE payments SET status = 'PENDING', paid_at = NULL WHERE payment_id = ?", pending.paymentId);
        assertEquals("PAYMENT_NOT_COLLECTED", code(() ->
                refunds.create(pending.tenant, pending.actor, pending.request("1000", null), "k1", "order-service")));
        Paid paid = qr("30000");
        Request usd = new Request(paid.paymentId, paid.orderId, null, new BigDecimal("1000"), "usd", "reason", List.of());
        assertEquals("CURRENCY_MISMATCH", code(() -> refunds.create(paid.tenant, paid.actor, usd, "k2", "order-service")));
        Request other = new Request(paid.paymentId, UUID.randomUUID(), null, new BigDecimal("1000"), "VND", "reason", List.of());
        assertEquals("PAYMENT_ORDER_MISMATCH", code(() -> refunds.create(paid.tenant, paid.actor, other, "k3", "order-service")));
        Request ghost = new Request(UUID.randomUUID(), paid.orderId, null, new BigDecimal("1000"), "VND", "reason", List.of());
        assertEquals("PAYMENT_NOT_FOUND", code(() -> refunds.create(paid.tenant, paid.actor, ghost, "k4", "order-service")));
        assertEquals("PAYMENT_NOT_FOUND", code(() ->
                refunds.create(UUID.randomUUID(), paid.actor, paid.request("1000", null), "k5", "order-service")));
        assertEquals(0, count("refunds", paid.paymentId));
    }

    @Test
    void concurrentRefundsNeverExceedThePaidAmount() throws Exception {
        Paid paid = qr("100000");
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String key = "return:" + UUID.randomUUID();
            Callable<Boolean> task = () -> {
                start.await();
                try {
                    refunds.create(paid.tenant, paid.actor, paid.request("30000", UUID.randomUUID()), key, "order-service");
                    return true;
                } catch (DomainException ex) {
                    assertEquals("REFUND_EXCEEDS_PAYMENT", ex.getErrorCode());
                    return false;
                }
            };
            results.add(pool.submit(task));
        }
        start.countDown();
        long succeeded = 0;
        for (Future<Boolean> result : results) {
            succeeded += result.get() ? 1 : 0;
        }
        pool.shutdown();
        assertEquals(3, succeeded);
        assertEquals(new BigDecimal("90000.00"), paid.refunded());
        assertEquals(3, count("refunds", paid.paymentId));
    }

    @Test
    void outboxRowCarriesTheCamelCasePayloadReportExpects() throws Exception {
        Paid paid = qr("100000");
        UUID orderItem = UUID.randomUUID();
        UUID product = UUID.randomUUID();
        Request request = new Request(paid.paymentId, paid.orderId, UUID.randomUUID(), new BigDecimal("25000"), "VND",
                "damaged", List.of(new Item(orderItem, UUID.randomUUID(), product, new BigDecimal("2.5"),
                new BigDecimal("25000"))));
        RefundView view = refunds.create(paid.tenant, paid.actor, request, "return:x", "order-service");
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT tenant_id, event_type, schema_version, aggregate_type, aggregate_id, status, payload::text AS payload
                FROM outbox_events WHERE aggregate_id = ?
                """, view.refundId());
        assertEquals("RefundSucceeded", row.get("event_type"));
        assertEquals(1, row.get("schema_version"));
        assertEquals("Refund", row.get("aggregate_type"));
        assertEquals("PENDING", row.get("status"));
        assertEquals(paid.tenant, row.get("tenant_id"));
        JsonNode payload = mapper.readTree((String) row.get("payload"));
        assertEquals(paid.tenant.toString(), payload.get("tenantId").asString());
        assertEquals(view.refundId().toString(), payload.get("refundId").asString());
        assertEquals(paid.orderId.toString(), payload.get("orderId").asString());
        assertEquals("VND", payload.get("currency").asString());
        assertEquals(0, new BigDecimal("25000").compareTo(payload.get("amount").decimalValue()));
        assertEquals(view.refundedAt(), Instant.parse(payload.get("refundedAt").asString()));
        JsonNode item = payload.get("items").get(0);
        assertEquals(orderItem.toString(), item.get("orderItemId").asString());
        assertEquals(0, new BigDecimal("2.5").compareTo(item.get("returnedQuantity").decimalValue()));
        assertEquals(0, new BigDecimal("25000").compareTo(item.get("allocatedAmount").decimalValue()));
        assertEquals("COMPLETE", view.allocationStatus());
        assertEquals(1, view.items().size());
    }

    @Test
    void feedPagesAcrossTenantsAndHonoursSince() throws Exception {
        Paid a = qr("100000");
        Paid b = qr("100000");
        jdbc.update("UPDATE refunds SET refunded_at = refunded_at - interval '10 days'"
                + " WHERE refund_id IN (SELECT refund_id FROM refunds)");
        Instant cut = Instant.now();
        Thread.sleep(20);
        List<UUID> expected = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Paid paid = i % 2 == 0 ? a : b;
            expected.add(refunds.create(paid.tenant, paid.actor, paid.request("1000", UUID.randomUUID()),
                    "return:" + UUID.randomUUID(), "order-service").refundId());
            Thread.sleep(5);
        }
        Refunds.Page first = refunds.succeededSince(cut, 0, 2);
        Refunds.Page second = refunds.succeededSince(cut, 1, 2);
        assertEquals(2, first.totalPages());
        assertEquals(expected.subList(0, 2), first.items().stream().map(RefundView::refundId).toList());
        assertEquals(expected.subList(2, 3), second.items().stream().map(RefundView::refundId).toList());
        assertEquals(a.tenant, first.items().get(0).tenantId());
        assertEquals(b.tenant, first.items().get(1).tenantId());
        assertTrue(refunds.succeededSince(cut, 2, 2).items().isEmpty());
        assertTrue(refunds.succeededSince(Instant.now().plusSeconds(60), 0, 2).items().isEmpty());
        assertEquals(0, refunds.succeededSince(Instant.now().plusSeconds(60), 0, 2).totalPages());
    }

    private String code(Runnable call) {
        return assertThrows(DomainException.class, call::run).getErrorCode();
    }

    private int count(String table, UUID paymentId) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE payment_id = ?", Integer.class, paymentId);
    }

    private Paid qr(String amount) {
        Paid paid = new Paid(amount);
        jdbc.update("""
                INSERT INTO payments (payment_id, tenant_id, order_id, initiated_by, method, status, amount, currency,
                    provider_name, provider_transaction_id, paid_at)
                VALUES (?, ?, ?, ?, 'QR', 'SUCCEEDED', ?, 'VND', 'MOCK_VIETQR', ?, now())
                """, paid.paymentId, paid.tenant, paid.orderId, paid.actor, new BigDecimal(amount), "MQR-" + paid.paymentId);
        return paid;
    }

    private Paid cash(String amount) {
        Paid paid = new Paid(amount);
        jdbc.update("""
                INSERT INTO payments (payment_id, tenant_id, order_id, initiated_by, confirmed_by, method, status,
                    amount, currency, cash_received, paid_at)
                VALUES (?, ?, ?, ?, ?, 'CASH', 'SUCCEEDED', ?, 'VND', ?, now())
                """, paid.paymentId, paid.tenant, paid.orderId, paid.actor, paid.actor, new BigDecimal(amount), new BigDecimal(amount));
        return paid;
    }

    private class Paid {
        final UUID tenant = UUID.randomUUID();
        final UUID orderId = UUID.randomUUID();
        final UUID paymentId = UUID.randomUUID();
        final UUID actor = UUID.randomUUID();

        Paid(String ignored) {
        }

        Request request(String amount, UUID returnId) {
            return new Request(paymentId, orderId, returnId, new BigDecimal(amount), "VND", "customer return", List.of());
        }

        BigDecimal refunded() {
            return jdbc.queryForObject("SELECT refunded_amount FROM payments WHERE payment_id = ?", BigDecimal.class, paymentId);
        }

        String status() {
            return jdbc.queryForObject("SELECT status FROM payments WHERE payment_id = ?", String.class, paymentId);
        }
    }
}
