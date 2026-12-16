package com.ragpos.payment_service.application.command;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.web.DomainException;
import com.ragpos.payment_service.application.port.out.PaymentProviderPort;
import com.ragpos.payment_service.application.query.PaymentView;
import com.ragpos.payment_service.application.query.WebhookResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * QR collection: Sales opens a QR session, the provider settles it by a signed callback (or the demo mock),
 * and Sales is told about every final state after the payment row is committed.
 * Transactions live in the {@link Store}; this class only validates, verifies signatures and notifies.
 */
@Service
public class QrPayments {

    private static final int EXPIRY_BATCH = 100;

    private final Store store;
    private final PaymentProviderPort provider;
    private final OrderNotifier orderNotifier;
    private final ObjectMapper objectMapper;
    private final boolean mockEnabled;

    public QrPayments(Store store, PaymentProviderPort provider, OrderNotifier orderNotifier, ObjectMapper objectMapper,
                      @Value("${ragpos.payment.mock-enabled:false}") boolean mockEnabled) {
        this.store = store;
        this.provider = provider;
        this.orderNotifier = orderNotifier;
        this.objectMapper = objectMapper;
        this.mockEnabled = mockEnabled;
    }

    public PaymentView create(UUID tenantId, UUID actorId, UUID orderId, UUID reservationId, BigDecimal amount,
                              String currency, String idempotencyKey, String sourceService) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.trim().length() > 128) {
            throw DomainException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Thiếu hoặc sai Idempotency-Key (tối đa 128 ký tự).");
        }
        if (actorId == null || orderId == null || reservationId == null) {
            throw DomainException.badRequest("VALIDATION_ERROR", "Thiếu orderId, reservationId hoặc actorId.");
        }
        if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2
                || (long) amount.precision() - amount.scale() > 16) {
            throw DomainException.badRequest("INVALID_AMOUNT", "Số tiền phải lớn hơn 0 và tối đa 2 chữ số thập phân.");
        }
        String code = currency == null || currency.isBlank() ? "VND" : currency.trim().toUpperCase();
        if (!code.matches("[A-Z]{3}")) {
            throw DomainException.badRequest("INVALID_CURRENCY", "Mã tiền tệ phải gồm 3 chữ cái.");
        }
        return store.create(new Create(tenantId, actorId, orderId, reservationId, amount.setScale(2), code,
                idempotencyKey.trim(), sourceService));
    }

    /** Reads one payment; an overdue PENDING QR is closed as EXPIRED on the way (and Sales is told). */
    public PaymentView get(UUID tenantId, UUID paymentId) {
        Transition transition = store.refresh(tenantId, paymentId)
                .orElseThrow(() -> DomainException.notFound("PAYMENT_NOT_FOUND", "Không tìm thấy giao dịch thanh toán."));
        notifyIfChanged(transition);
        return transition.payment();
    }

    public List<PaymentView> byOrder(UUID tenantId, UUID orderId) {
        return store.byOrder(tenantId, orderId);
    }

    /** Sales cancels a pending QR. Idempotent for EXPIRED/FAILED; 409 once the payment succeeded. */
    public PaymentView expire(UUID tenantId, UUID paymentId) {
        Transition transition = store.expire(tenantId, paymentId);
        notifyIfChanged(transition);
        return transition.payment();
    }

    public int expireOverdue() {
        List<PaymentView> expired = store.expireOverdue(EXPIRY_BATCH);
        expired.forEach(orderNotifier::paymentResult);
        return expired.size();
    }

    /** Provider callback: signature first, nothing is stored for an unsigned or malformed body. */
    public WebhookResult handleWebhook(String providerName, String rawBody, String signature) {
        if (!provider.name().equalsIgnoreCase(providerName)) {
            return new WebhookResult(404, "UNKNOWN_PROVIDER", null, null);
        }
        if (!provider.verifySignature(rawBody, signature)) {
            return new WebhookResult(401, "INVALID_SIGNATURE", null, null);
        }
        ProviderEvent event;
        try {
            event = objectMapper.readValue(rawBody, ProviderEvent.class);
        } catch (RuntimeException ex) {
            return new WebhookResult(400, "MALFORMED_PAYLOAD", null, null);
        }
        if (event == null || blankOrLong(event.eventId()) || blankOrLong(event.transactionId())) {
            return new WebhookResult(400, "MALFORMED_PAYLOAD", null, null);
        }
        return apply(event, rawBody);
    }

    /** Demo only (PAYMENT_MOCK_ENABLED=true): applies the result a real acquirer would send. */
    public PaymentView simulate(UUID tenantId, UUID paymentId, boolean success) {
        if (!mockEnabled) {
            throw DomainException.notFound("MOCK_DISABLED", "Chế độ giả lập thanh toán đang tắt.");
        }
        PaymentView payment = store.find(tenantId, paymentId)
                .orElseThrow(() -> DomainException.notFound("PAYMENT_NOT_FOUND", "Không tìm thấy giao dịch thanh toán."));
        if (!"QR".equals(payment.method())) {
            throw DomainException.badRequest("NOT_QR", "Chỉ giả lập được giao dịch QR.");
        }
        ProviderEvent event = new ProviderEvent("mock-" + UUID.randomUUID(), payment.providerTransactionId(),
                success ? "SUCCEEDED" : "FAILED", payment.amount(), payment.currency(), Instant.now().toString());
        WebhookResult result = apply(event, objectMapper.writeValueAsString(event));
        if (!"APPLIED".equals(result.code())) {
            throw DomainException.conflict(result.code(), "Không áp dụng được kết quả giả lập: " + result.code());
        }
        return get(tenantId, paymentId);
    }

    private WebhookResult apply(ProviderEvent event, String rawBody) {
        Applied applied = store.applyProviderResult(provider.name(), event, rawBody);
        if (applied.changed() != null) {
            orderNotifier.paymentResult(applied.changed());
        }
        return applied.result();
    }

    private void notifyIfChanged(Transition transition) {
        if (transition.changed()) {
            orderNotifier.paymentResult(transition.payment());
        }
    }

    private static boolean blankOrLong(String value) {
        return value == null || value.isBlank() || value.length() > 150;
    }

    public record Create(UUID tenantId, UUID actorId, UUID orderId, UUID reservationId, BigDecimal amount,
                         String currency, String idempotencyKey, String sourceService) {
    }

    /** Body of a provider callback (also produced by the mock confirm/fail endpoints). */
    public record ProviderEvent(String eventId, String transactionId, String status, BigDecimal amount,
                                String currency, String paidAt) {
    }

    public record Transition(PaymentView payment, boolean changed) {
    }

    /** {@code changed} is the payment after a state change Sales must hear about, else null. */
    public record Applied(WebhookResult result, PaymentView changed) {
    }

    public interface Store {
        PaymentView create(Create command);
        Optional<PaymentView> find(UUID tenantId, UUID paymentId);
        Optional<Transition> refresh(UUID tenantId, UUID paymentId);
        List<PaymentView> byOrder(UUID tenantId, UUID orderId);
        Transition expire(UUID tenantId, UUID paymentId);
        List<PaymentView> expireOverdue(int limit);
        Applied applyProviderResult(String providerName, ProviderEvent event, String rawBody);
    }

    /** Must not throw: Sales also polls/reconciles, so a lost notification is tolerated. */
    public interface OrderNotifier {
        void paymentResult(PaymentView payment);
    }
}
