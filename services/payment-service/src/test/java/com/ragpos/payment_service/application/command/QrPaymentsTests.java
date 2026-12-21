package com.ragpos.payment_service.application.command;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.web.DomainException;
import com.ragpos.payment_service.adapter.out.provider.TestVietQrProvider;
import com.ragpos.payment_service.application.query.PaymentView;
import com.ragpos.payment_service.application.query.WebhookResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

class QrPaymentsTests {

    private static final String SECRET = "unit-test-webhook-secret";
    private static final String BODY = """
            {"eventId":"evt-1","transactionId":"MQR-1","status":"SUCCEEDED","amount":45000,"currency":"VND"}""";

    private final QrPayments.Store store = mock(QrPayments.Store.class);
    private final QrPayments.OrderNotifier notifier = mock(QrPayments.OrderNotifier.class);
    private final TestVietQrProvider provider = new TestVietQrProvider(SECRET, 10);

    private QrPayments payments(TestVietQrProvider provider) {
        return new QrPayments(store, Optional.ofNullable(provider), notifier, JsonMapper.builder().build());
    }

    @Test
    void validSignatureIsAppliedAndSalesIsNotified() {
        PaymentView changed = view("SUCCEEDED");
        when(store.applyProviderResult(eq("TEST_VIETQR"), any(), eq(BODY))).thenReturn(new QrPayments.Applied(
                new WebhookResult(200, "APPLIED", changed.paymentId(), "SUCCEEDED"), changed));
        WebhookResult result = payments(provider).handleWebhook("test_vietqr", BODY, provider.sign(BODY).toUpperCase());
        assertEquals(200, result.httpStatus());
        assertEquals("APPLIED", result.code());
        verify(store).applyProviderResult(eq("TEST_VIETQR"), argThat(event -> "evt-1".equals(event.eventId())
                && "MQR-1".equals(event.transactionId())), eq(BODY));
        verify(notifier).paymentResult(changed);
    }

    @Test
    void signatureMismatchIsRejectedWithoutTouchingState() {
        var service = payments(provider);
        assertEquals(401, service.handleWebhook("TEST_VIETQR", BODY, null).httpStatus());
        assertEquals(401, service.handleWebhook("TEST_VIETQR", BODY, "deadbeef").httpStatus());
        String tampered = BODY.replace("45000", "1");
        WebhookResult result = service.handleWebhook("TEST_VIETQR", tampered, provider.sign(BODY));
        assertEquals(401, result.httpStatus());
        assertEquals("INVALID_SIGNATURE", result.code());
        verifyNoInteractions(store, notifier);
    }

    @Test
    void emptyWebhookSecretRejectsEverySignature() {
        var unsigned = new TestVietQrProvider("", 10);
        var service = payments(unsigned);
        assertEquals(401, service.handleWebhook("TEST_VIETQR", BODY, provider.sign(BODY)).httpStatus());
        assertEquals(401, service.handleWebhook("TEST_VIETQR", BODY, "").httpStatus());
        verifyNoInteractions(store, notifier);
    }

    @Test
    void unknownProviderAndMalformedBodyAreRejectedBeforeTheStore() {
        var service = payments(provider);
        assertEquals(404, service.handleWebhook("vnpay", BODY, provider.sign(BODY)).httpStatus());
        String garbage = "not-json";
        assertEquals(400, service.handleWebhook("TEST_VIETQR", garbage, provider.sign(garbage)).httpStatus());
        String noEvent = "{\"transactionId\":\"MQR-1\",\"status\":\"SUCCEEDED\"}";
        assertEquals(400, service.handleWebhook("TEST_VIETQR", noEvent, provider.sign(noEvent)).httpStatus());
        verifyNoInteractions(store, notifier);
    }

    @Test
    void withoutAProviderQrIsUnavailableAndWebhooksAreUnknown() {
        var service = payments(null);
        UUID id = UUID.randomUUID();
        var ex = assertThrows(DomainException.class, () -> service.create(id, id, id, id,
                BigDecimal.TEN, "VND", "k", "order-service"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatus());
        assertEquals("QR_INTEGRATION_UNAVAILABLE", ex.getErrorCode());
        WebhookResult webhook = service.handleWebhook("TEST_VIETQR", BODY, provider.sign(BODY));
        assertEquals(404, webhook.httpStatus());
        assertEquals("UNKNOWN_PROVIDER", webhook.code());
        verifyNoInteractions(store, notifier);
    }

    @Test
    void createValidatesBeforeTheStore() {
        var service = payments(provider);
        UUID id = UUID.randomUUID();
        assertEquals("IDEMPOTENCY_KEY_REQUIRED", assertThrows(DomainException.class, () -> service.create(id, id, id, id,
                new BigDecimal("1"), "VND", " ", "order-service")).getErrorCode());
        assertEquals("INVALID_AMOUNT", assertThrows(DomainException.class, () -> service.create(id, id, id, id,
                new BigDecimal("1.005"), "VND", "k", "order-service")).getErrorCode());
        assertEquals("INVALID_AMOUNT", assertThrows(DomainException.class, () -> service.create(id, id, id, id,
                BigDecimal.ZERO, "VND", "k", "order-service")).getErrorCode());
        assertEquals("INVALID_CURRENCY", assertThrows(DomainException.class, () -> service.create(id, id, id, id,
                BigDecimal.TEN, "VNDX", "k", "order-service")).getErrorCode());
        assertEquals("VALIDATION_ERROR", assertThrows(DomainException.class, () -> service.create(id, id, id, null,
                BigDecimal.TEN, "VND", "k", "order-service")).getErrorCode());
        verifyNoInteractions(store);
        service.create(id, id, id, id, new BigDecimal("45000.5"), null, " k ", "order-service");
        verify(store).create(new QrPayments.Create(id, id, id, id, new BigDecimal("45000.50"), "VND", "k", "order-service"));
    }

    @Test
    void qrPayloadFollowsEmvcoLayout() {
        UUID order = UUID.randomUUID();
        var session = provider.createQrSession(UUID.randomUUID(), order, new BigDecimal("45000.00"), "VND");
        assertTrue(session.qrPayload().startsWith("000201010212"));
        assertTrue(session.qrPayload().contains("540545000"));
        assertTrue(session.qrPayload().matches(".*6304[0-9A-F]{4}"));
        assertTrue(session.transactionId().startsWith("MQR-"));
        assertTrue(session.expiresAt().isAfter(Instant.now().plusSeconds(9 * 60)));
    }

    private static PaymentView view(String status) {
        return new PaymentView(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "QR", status,
                new BigDecimal("45000.00"), "VND", null, "TEST_VIETQR", "MQR-1", "qr", Instant.now(), Instant.now(),
                Instant.now());
    }
}
