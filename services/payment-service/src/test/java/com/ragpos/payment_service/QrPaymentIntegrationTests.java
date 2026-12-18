package com.ragpos.payment_service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.ragpos.common.web.DomainException;
import com.ragpos.payment_service.adapter.out.provider.MockVietQrProvider;
import com.ragpos.payment_service.application.command.CashPayment;
import com.ragpos.payment_service.application.command.CashPayment.Outcome;
import com.ragpos.payment_service.application.command.QrPayments;
import com.ragpos.payment_service.application.query.PaymentView;
import com.ragpos.payment_service.application.query.WebhookResult;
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

@EnabledIfEnvironmentVariable(named = "PAYMENT_TEST_JDBC_URL", matches = ".+")
@SpringBootTest
class QrPaymentIntegrationTests {

    private static final String SCHEMA = "payment_qr_test_" + UUID.randomUUID().toString().replace("-", "");

    @Autowired QrPayments qr;
    @Autowired CashPayment cash;
    @Autowired MockVietQrProvider provider;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean CashPayment.Inventory inventory;
    @MockitoBean QrPayments.OrderNotifier notifier;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws Exception {
        try (var connection = dataSource().getConnection(); var sql = connection.createStatement()) {
            sql.execute("CREATE SCHEMA " + SCHEMA);
            sql.execute("SET search_path TO " + SCHEMA);
            Path scripts = Path.of("../../infra/postgres/sql");
            for (String file : new String[] {"common/operation_requests.sql", "06_payment.sql"}) {
                sql.execute(Files.readString(scripts.resolve(file)));
            }
        }
        var ds = dataSource();
        ds.setCurrentSchema(SCHEMA);
        registry.add("spring.datasource.url", ds::getURL);
        registry.add("spring.datasource.username", ds::getUser);
        registry.add("spring.datasource.password", ds::getPassword);
        registry.add("PAYMENT_INTERNAL_TOKEN", () -> UUID.randomUUID().toString().replace("-", ""));
        registry.add("ragpos.payment.webhook-secret", () -> "qr-integration-webhook-secret");
        registry.add("ragpos.payment.mock-enabled", () -> "true");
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
    void createIsIdempotentAndReusesTheOpenQr() {
        Order order = new Order();
        PaymentView created = order.qr("k1", "45000");
        assertEquals("QR", created.method());
        assertEquals("PENDING", created.status());
        assertEquals("MOCK_VIETQR", created.providerName());
        assertEquals("MQR-" + created.paymentId(), created.providerTransactionId());
        assertTrue(created.qrPayload().startsWith("000201"));
        assertNotNull(created.expiresAt());
        assertEquals(created.paymentId(), order.qr("k1", "45000").paymentId());
        assertEquals(created.paymentId(), order.qr("k2", "45000").paymentId());
        assertEquals("IDEMPOTENCY_KEY_REUSED", assertThrows(DomainException.class, () -> order.qr("k1", "1")).getErrorCode());
        assertEquals("QR_PAYMENT_PENDING", assertThrows(DomainException.class, () -> order.qr("k3", "1")).getErrorCode());
        assertEquals(1, count("SELECT count(*) FROM payments WHERE tenant_id = ?", order.tenant));
        assertEquals("PAYMENT_NOT_FOUND", assertThrows(DomainException.class,
                () -> qr.get(UUID.randomUUID(), created.paymentId())).getErrorCode());
    }

    @Test
    void pendingQrBlocksCashAndCloseUntilExpired() {
        Order order = new Order();
        PaymentView created = order.qr("k1", "45000");
        when(inventory.guarantee(any(), any(), any(), any())).thenReturn(true);
        assertEquals(Outcome.PAYMENT_PENDING, cash.collect(order.cash()).outcome());
        assertFalse(cash.closeUnpaid(order.tenant, order.id, order.actor));
        verifyNoInteractions(inventory);

        PaymentView expired = qr.expire(order.tenant, created.paymentId());
        assertEquals("EXPIRED", expired.status());
        verify(notifier).paymentResult(argThat(p -> p.paymentId().equals(created.paymentId()) && "EXPIRED".equals(p.status())));
        assertEquals("EXPIRED", qr.expire(order.tenant, created.paymentId()).status());
        assertEquals(Outcome.PAID, cash.collect(order.cash()).outcome());
        assertEquals("PAYMENT_ALREADY_COLLECTED", assertThrows(DomainException.class, () -> order.qr("k2", "45000")).getErrorCode());
    }

    @Test
    void pendingCashOrClosedOrderBlocksQr() {
        Order order = new Order();
        jdbc.update("""
                INSERT INTO operation_requests (tenant_id, operation_type, request_key, request_hash, status, result_data)
                VALUES (?, 'COLLECT_CASH', ?, 'h', 'PROCESSING', jsonb_build_object('order_id', CAST(? AS uuid)))
                """, order.tenant, UUID.randomUUID().toString(), order.id);
        assertEquals("CASH_PAYMENT_PENDING", assertThrows(DomainException.class, () -> order.qr("k1", "45000")).getErrorCode());
        assertEquals(0, count("SELECT count(*) FROM operation_requests WHERE tenant_id = ? AND operation_type = 'QR_PAYMENT_CREATE'", order.tenant));

        Order closed = new Order();
        assertEquals(CashPayment.CloseOutcome.CLOSED_UNPAID,
                cash.verifyAndCloseUnpaid(closed.tenant, closed.id).outcome());
        assertEquals("ORDER_CLOSED", assertThrows(DomainException.class, () -> closed.qr("k1", "45000")).getErrorCode());
    }

    @Test
    void verificationDoesNotCloseOverdueQrWhileItIsStillPending() {
        Order order = new Order();
        PaymentView created = order.qr("k1", "45000");
        jdbc.update("UPDATE payments SET expires_at = now() - interval '1 minute' WHERE payment_id = ?",
                created.paymentId());
        assertEquals(CashPayment.CloseOutcome.UNKNOWN, cash.verifyAndCloseUnpaid(order.tenant, order.id).outcome());
        assertEquals("EXPIRED", qr.expire(order.tenant, created.paymentId()).status());
        assertEquals(CashPayment.CloseOutcome.CLOSED_UNPAID,
                cash.verifyAndCloseUnpaid(order.tenant, order.id).outcome());
    }

    @Test
    void signedSuccessIsAppliedOnceAndDuplicatesAreIgnored() {
        Order order = new Order();
        PaymentView created = order.qr("k1", "45000");
        String body = event("evt-" + UUID.randomUUID(), created.providerTransactionId(), "SUCCEEDED", "45000");
        WebhookResult applied = qr.handleWebhook("MOCK_VIETQR", body, provider.sign(body));
        assertEquals(200, applied.httpStatus());
        assertEquals("APPLIED", applied.code());
        PaymentView paid = qr.get(order.tenant, created.paymentId());
        assertEquals("SUCCEEDED", paid.status());
        assertNotNull(paid.paidAt());
        assertEquals("DUPLICATE_IGNORED", qr.handleWebhook("MOCK_VIETQR", body, provider.sign(body)).code());
        verify(notifier, times(1)).paymentResult(any());
        assertEquals(1, count("SELECT count(*) FROM payment_notifications WHERE payment_id = ? AND processing_status = 'APPLIED'",
                created.paymentId()));
        assertEquals(Outcome.ALREADY_PAID, cash.collect(order.cash()).outcome());
    }

    @Test
    void badSignatureAndAmountMismatchChangeNothing() {
        Order order = new Order();
        PaymentView created = order.qr("k1", "45000");
        String body = event("evt-" + UUID.randomUUID(), created.providerTransactionId(), "SUCCEEDED", "45000");
        assertEquals(401, qr.handleWebhook("MOCK_VIETQR", body, "00").httpStatus());
        assertEquals(0, count("SELECT count(*) FROM payment_notifications WHERE payment_id = ?", created.paymentId()));
        String wrongAmount = event("evt-" + UUID.randomUUID(), created.providerTransactionId(), "SUCCEEDED", "1");
        assertEquals(409, qr.handleWebhook("MOCK_VIETQR", wrongAmount, provider.sign(wrongAmount)).httpStatus());
        assertEquals("PENDING", qr.get(order.tenant, created.paymentId()).status());
        verifyNoInteractions(notifier);
    }

    @Test
    void lateSuccessAfterExpiryIsRejectedAndSchedulerExpiresOverdue() {
        Order order = new Order();
        PaymentView created = order.qr("k1", "45000");
        jdbc.update("UPDATE payments SET expires_at = now() - interval '1 minute' WHERE payment_id = ?", created.paymentId());
        String body = event("evt-" + UUID.randomUUID(), created.providerTransactionId(), "SUCCEEDED", "45000");
        WebhookResult late = qr.handleWebhook("MOCK_VIETQR", body, provider.sign(body));
        assertEquals("QR_EXPIRED", late.code());
        assertEquals("EXPIRED", late.status());
        assertEquals(1, count("SELECT count(*) FROM payment_notifications WHERE payment_id = ? AND processing_status = 'REJECTED'",
                created.paymentId()));
        assertEquals(0, count("SELECT count(*) FROM payments WHERE payment_id = ? AND paid_at IS NOT NULL", created.paymentId()));

        Order other = new Order();
        PaymentView overdue = other.qr("k1", "1000");
        jdbc.update("UPDATE payments SET expires_at = now() - interval '1 minute' WHERE payment_id = ?", overdue.paymentId());
        assertTrue(qr.expireOverdue() >= 1);
        assertEquals("EXPIRED", qr.get(other.tenant, overdue.paymentId()).status());
    }

    @Test
    void mockConfirmAndFailGoThroughTheSameRules() {
        Order order = new Order();
        PaymentView created = order.qr("k1", "45000");
        assertEquals("FAILED", qr.simulate(order.tenant, created.paymentId(), false).status());
        assertEquals("PAYMENT_NOT_PENDING", assertThrows(DomainException.class,
                () -> qr.simulate(order.tenant, created.paymentId(), true)).getErrorCode());
        Order second = new Order();
        PaymentView next = second.qr("k1", "45000");
        assertEquals("SUCCEEDED", qr.simulate(second.tenant, next.paymentId(), true).status());
        assertEquals("PAYMENT_NOT_FOUND", assertThrows(DomainException.class,
                () -> qr.simulate(UUID.randomUUID(), next.paymentId(), true)).getErrorCode());
    }

    @Test
    void concurrentQrAndCashOnlyOneWins() throws Exception {
        Order order = new Order();
        when(inventory.guarantee(any(), any(), any(), any())).thenReturn(true);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var qrAttempt = pool.submit(() -> { start.await(); try { return order.qr("k1", "45000").status(); }
                    catch (DomainException ex) { return ex.getErrorCode(); } });
            var cashAttempt = pool.submit(() -> { start.await(); return cash.collect(order.cash()).outcome().name(); });
            start.countDown();
            String qrResult = qrAttempt.get(15, TimeUnit.SECONDS);
            String cashResult = cashAttempt.get(15, TimeUnit.SECONDS);
            assertTrue(("PENDING".equals(qrResult) && "PAYMENT_PENDING".equals(cashResult))
                    || ("PAID".equals(cashResult) && ("PAYMENT_ALREADY_COLLECTED".equals(qrResult)
                    || "CASH_PAYMENT_PENDING".equals(qrResult))), qrResult + " / " + cashResult);
        }
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private static String event(String eventId, String transactionId, String status, String amount) {
        return """
                {"eventId":"%s","transactionId":"%s","status":"%s","amount":%s,"currency":"VND"}"""
                .formatted(eventId, transactionId, status, amount);
    }

    private class Order {
        final UUID tenant = UUID.randomUUID();
        final UUID id = UUID.randomUUID();
        final UUID actor = UUID.randomUUID();
        final UUID reservation = UUID.randomUUID();

        PaymentView qr(String key, String amount) {
            return qr.create(tenant, actor, id, reservation, new BigDecimal(amount), "VND", key, "order-service");
        }

        CashPayment.Request cash() {
            return new CashPayment.Request(tenant, actor, id, reservation, UUID.randomUUID(),
                    new BigDecimal("45000"), "VND", new BigDecimal("50000"));
        }
    }
}
