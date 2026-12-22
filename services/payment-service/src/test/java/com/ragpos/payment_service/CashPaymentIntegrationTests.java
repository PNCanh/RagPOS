package com.ragpos.payment_service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.ragpos.payment_service.application.command.CashPayment;
import com.ragpos.payment_service.application.command.CashPayment.CloseOutcome;
import com.ragpos.payment_service.application.command.CashPayment.Outcome;
import com.ragpos.payment_service.application.command.CashPayment.Request;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@EnabledIfEnvironmentVariable(named = "PAYMENT_TEST_JDBC_URL", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CashPaymentIntegrationTests {

    private static final String SCHEMA = "payment_test_" + UUID.randomUUID().toString().replace("-", "");
    private static final String TOKEN = UUID.randomUUID().toString().replace("-", "");

    @Autowired CashPayment payment;
    @Autowired CashPayment.Store store;
    @Autowired ObjectProvider<CashPayment.Inventory> inventoryProvider;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean CashPayment.Inventory inventory;
    @LocalServerPort int port;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws Exception {
        var admin = dataSource();
        try (var connection = admin.getConnection(); var sql = connection.createStatement()) {
            sql.execute("CREATE SCHEMA " + SCHEMA);
            sql.execute("SET search_path TO " + SCHEMA);
            Path scripts = Path.of("../../infra/postgres/sql");
            for (String file : new String[] {"common/operation_requests.sql", "06_payment.sql", "06_payment_methods.sql"}) {
                sql.execute(Files.readString(scripts.resolve(file)));
            }
        }
        var ds = dataSource();
        ds.setCurrentSchema(SCHEMA);
        registry.add("spring.datasource.url", ds::getURL);
        registry.add("spring.datasource.username", ds::getUser);
        registry.add("spring.datasource.password", ds::getPassword);
        registry.add("PAYMENT_INTERNAL_TOKEN", () -> TOKEN);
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
    void savesCashAndChangeThenReplaysBeforeInventory() {
        Request request = request("45000", "50000");
        when(inventory.guarantee(any(), any(), any(), any())).thenReturn(true);
        var paid = payment.collect(request);
        assertEquals(Outcome.PAID, paid.outcome());
        assertEquals(paid, new CashPayment(store, inventoryProvider).collect(request));
        verify(inventory).guarantee(request.tenantId(), request.orderId(), request.reservationId(), request.operationId());
        assertEquals(new BigDecimal("5000.00"), jdbc.queryForObject(
                "SELECT cash_change FROM payments WHERE payment_id = ?", BigDecimal.class, paid.paymentId()));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM payments WHERE payment_id = ? AND initiated_by = ? AND confirmed_by = ?
                """, Integer.class, paid.paymentId(), request.actorId(), request.actorId()));
        assertFalse(payment.closeUnpaid(request.tenantId(), request.orderId(), request.actorId()));
        assertEquals(Outcome.OPERATION_MISMATCH, payment.collect(new Request(request.tenantId(), request.actorId(),
                request.orderId(), request.reservationId(), request.operationId(), request.amount(), "VND",
                new BigDecimal("60000"))).outcome());
    }

    @Test
    void closeIsDurableAndDoesNotAffectAnotherTenant() {
        Request request = request("0", "0");
        assertTrue(payment.closeUnpaid(request.tenantId(), request.orderId(), request.actorId()));
        assertTrue(payment.closeUnpaid(request.tenantId(), request.orderId(), request.actorId()));
        assertEquals(Outcome.CASH_REFUSED, payment.collect(request).outcome());
        assertEquals(Outcome.CASH_REFUSED, payment.collect(request).outcome());
        verifyNoInteractions(inventory);
        when(inventory.guarantee(any(), any(), any(), any())).thenReturn(true);
        var other = new Request(UUID.randomUUID(), request.actorId(), request.orderId(), request.reservationId(),
                request.operationId(), request.amount(), "VND", request.cashReceived());
        var paid = payment.collect(other);
        assertEquals(Outcome.PAID, paid.outcome());
        assertEquals(new BigDecimal("0.00"), jdbc.queryForObject(
                "SELECT cash_received FROM payments WHERE payment_id = ?", BigDecimal.class, paid.paymentId()));
    }

    @Test
    void replaysPersistedPaymentAfterStartingANewApplicationContextWithoutInventory() {
        Request request = request("45000", "50000");
        when(inventory.guarantee(any(), any(), any(), any())).thenReturn(true);
        var paid = payment.collect(request);
        Request pending = request("12000", "12000");
        when(inventory.guarantee(eq(pending.tenantId()), any(), any(), any()))
                .thenThrow(new IllegalStateException("Inventory timeout"));
        assertThrows(IllegalStateException.class, () -> payment.collect(pending));
        var source = dataSource();
        source.setCurrentSchema(SCHEMA);
        try (var restarted = new SpringApplicationBuilder(PaymentServiceApplication.class)
                .web(WebApplicationType.NONE).run(
                        "--PAYMENT_INTERNAL_TOKEN=" + TOKEN,
                        "--spring.datasource.url=" + source.getURL(),
                        "--spring.datasource.username=" + source.getUser(),
                        "--spring.datasource.password=" + source.getPassword())) {
            var recovered = restarted.getBean(CashPayment.class);
            assertEquals(paid, recovered.collect(request));
            assertEquals(Outcome.PAYMENT_PENDING, recovered.lookup(pending.tenantId(), pending.orderId(),
                    pending.operationId()).outcome());
            assertEquals(Outcome.UNAVAILABLE, recovered.collect(pending).outcome());
            assertFalse(recovered.closeUnpaid(pending.tenantId(), pending.orderId(), pending.actorId()));
            assertFalse(recovered.closeUnpaid(request.tenantId(), request.orderId(), request.actorId()));
            assertEquals(Outcome.UNAVAILABLE, recovered.collect(request("45000", "50000")).outcome());
        }
    }

    @Test
    void concurrentRetriesShareOneReceiptAndLookupDoesNotAdvancePayment() throws Exception {
        var request = request("45000", "50000");
        var entered = new CountDownLatch(2);
        when(inventory.guarantee(any(), any(), any(), any())).thenAnswer(call -> {
            entered.countDown();
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            return true;
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> payment.collect(request));
            var second = pool.submit(() -> payment.collect(request));
            var paid = first.get(15, TimeUnit.SECONDS);
            assertEquals(Outcome.PAID, paid.outcome());
            assertEquals(paid, second.get(15, TimeUnit.SECONDS));
            assertEquals(paid, payment.lookup(request.tenantId(), request.orderId(), request.operationId()));
            assertEquals(Outcome.UNKNOWN, payment.lookup(UUID.randomUUID(), request.orderId(), request.operationId()).outcome());
            assertEquals(Outcome.UNKNOWN, payment.lookup(request.tenantId(), UUID.randomUUID(), request.operationId()).outcome());
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM payments WHERE tenant_id = ?",
                Integer.class, request.tenantId()));
    }

    @Test
    void racingDifferentOperationsOnlyAllowOneCollection() throws Exception {
        Request first = request("45000", "50000");
        var other = new Request(first.tenantId(), first.actorId(), first.orderId(), first.reservationId(),
                UUID.randomUUID(), first.amount(), first.currency(), first.cashReceived());
        when(inventory.guarantee(any(), any(), any(), any())).thenReturn(true);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = pool.submit(() -> { start.await(); return payment.collect(first).outcome(); });
            var two = pool.submit(() -> { start.await(); return payment.collect(other).outcome(); });
            start.countDown();
            var results = java.util.List.of(one.get(10, TimeUnit.SECONDS), two.get(10, TimeUnit.SECONDS));
            assertTrue(results.contains(Outcome.PAID));
            assertTrue(results.contains(Outcome.PAYMENT_PENDING) || results.contains(Outcome.ALREADY_PAID));
        }
        verify(inventory).guarantee(any(), any(), any(), any());
    }

    @Test
    void concurrentCloseAndAnotherCollectionCannotPassPendingPayment() throws Exception {
        Request request = request("45000", "45000");
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        when(inventory.guarantee(any(), any(), any(), any())).thenAnswer(call -> {
            entered.countDown();
            assertTrue(resume.await(10, TimeUnit.SECONDS));
            return true;
        });
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var original = threads.submit(() -> payment.collect(request));
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                assertFalse(payment.closeUnpaid(request.tenantId(), request.orderId(), request.actorId()));
                assertEquals(CloseOutcome.UNKNOWN,
                        payment.verifyAndCloseUnpaid(request.tenantId(), request.orderId()).outcome());
                var second = new Request(request.tenantId(), request.actorId(), request.orderId(),
                        request.reservationId(), UUID.randomUUID(), request.amount(), "VND", request.cashReceived());
                assertEquals(Outcome.PAYMENT_PENDING, payment.collect(second).outcome());
            } finally {
                resume.countDown();
            }
            assertEquals(Outcome.PAID, original.get(10, TimeUnit.SECONDS).outcome());
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM payments WHERE tenant_id = ? AND order_id = ?",
                Integer.class, request.tenantId(), request.orderId()));
        var paid = payment.lookup(request.tenantId(), request.orderId(), request.operationId());
        var verified = payment.verifyAndCloseUnpaid(request.tenantId(), request.orderId());
        assertEquals(CloseOutcome.PAID, verified.outcome());
        assertEquals(paid.paymentId(), verified.paymentId());
        assertEquals(paid.paidAt(), verified.paidAt());
    }

    @Test
    void verifiedCloseCanBeReplayedAndBlocksCashBeforeContactingInventory() {
        Request request = request("45000", "50000");
        var closed = payment.verifyAndCloseUnpaid(request.tenantId(), request.orderId());
        assertEquals(CloseOutcome.CLOSED_UNPAID, closed.outcome());
        assertEquals(closed, payment.verifyAndCloseUnpaid(request.tenantId(), request.orderId()));
        assertEquals(Outcome.CASH_REFUSED, payment.collect(request).outcome());
        verifyNoInteractions(inventory);
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM operation_requests WHERE tenant_id = ? AND operation_type = 'CLOSE_UNPAID'
                """, Integer.class, request.tenantId()));
    }

    @Test
    void ambiguousInventoryResultKeepsOperationAndDefinitiveRefusalIsReplayed() {
        Request request = request("45000", "50000");
        when(inventory.guarantee(any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("unknown outcome")).thenReturn(false);
        assertThrows(IllegalStateException.class, () -> payment.collect(request));
        assertEquals(Outcome.PAYMENT_PENDING, payment.lookup(request.tenantId(), request.orderId(),
                request.operationId()).outcome());
        assertFalse(payment.closeUnpaid(request.tenantId(), request.orderId(), request.actorId()));
        assertEquals(Outcome.CASH_REFUSED, payment.collect(request).outcome());
        assertEquals(Outcome.CASH_REFUSED, payment.collect(request).outcome());
        verify(inventory, times(2)).guarantee(request.tenantId(), request.orderId(), request.reservationId(),
                request.operationId());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM payments WHERE tenant_id = ?", Integer.class,
                request.tenantId()));
    }

    @Test
    void readinessAndInternalHttpAuthenticationAndReplay() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            String url = "http://127.0.0.1:" + port;
            var health = HttpRequest.newBuilder(URI.create(url + "/actuator/health/readiness")).GET().build();
            assertEquals(200, client.send(health, HttpResponse.BodyHandlers.discarding()).statusCode());
            Request request = request("45000", "50000");
            String body = """
                    {"tenantId":"%s","actorId":"%s","orderId":"%s","reservationId":"%s","operationId":"%s",
                     "amount":45000,"currency":"VND","cashReceived":50000}
                    """.formatted(request.tenantId(), request.actorId(), request.orderId(), request.reservationId(),
                    request.operationId());
            var endpoint = URI.create(url + "/internal/payments/cash");
            var lookup = URI.create(endpoint + "/" + request.tenantId() + "/" + request.orderId()
                    + "/" + request.operationId());
            var read = HttpRequest.newBuilder(lookup).header("Authorization", "Bearer " + TOKEN).GET().build();
            assertEquals(401, client.send(HttpRequest.newBuilder(lookup).header("Authorization", "Bearer wrong")
                    .GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(404, client.send(read, HttpResponse.BodyHandlers.discarding()).statusCode());
            var denied = HttpRequest.newBuilder(endpoint).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            assertEquals(401, client.send(denied, HttpResponse.BodyHandlers.discarding()).statusCode());
            verifyNoInteractions(inventory);
            when(inventory.guarantee(any(), any(), any(), any())).thenReturn(true);
            var allowed = HttpRequest.newBuilder(endpoint).header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + TOKEN).POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var paid = client.send(allowed, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, paid.statusCode());
            assertTrue(paid.body().contains("paymentId"));
            assertEquals(paid.body(), client.send(read, HttpResponse.BodyHandlers.ofString()).body());
            assertEquals(paid.body(), client.send(allowed, HttpResponse.BodyHandlers.ofString()).body());
        }
    }

    private static Request request(String amount, String received) {
        return new Request(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), new BigDecimal(amount), "VND", new BigDecimal(received));
    }
}
