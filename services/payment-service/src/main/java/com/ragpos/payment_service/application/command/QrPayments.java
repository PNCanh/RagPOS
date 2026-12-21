package com.ragpos.payment_service.application.command;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.common.web.DomainException;
import com.ragpos.payment_service.application.port.out.PaymentProviderPort;
import com.ragpos.payment_service.application.query.PaymentView;
import com.ragpos.payment_service.application.query.WebhookResult;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * QR collection: Sales opens a QR session, the provider settles it by a signed callback,
 * and Sales is told about every final state after the payment row is committed.
 * No provider is bundled: until one is configured, opening a QR answers 503 QR_INTEGRATION_UNAVAILABLE
 * and every webhook answers 404 UNKNOWN_PROVIDER. The POS currently collects cash only.
 * Transactions live in the {@link Store}; this class only validates, verifies signatures and notifies.
 */
@Service
public class QrPayments {

    private static final int EXPIRY_BATCH = 100;

    private final Store store;
    private final Optional<PaymentProviderPort> provider;
    private final OrderNotifier orderNotifier;
    private final ObjectMapper objectMapper;

    public QrPayments(Store store, Optional<PaymentProviderPort> provider, OrderNotifier orderNotifier,
                      ObjectMapper objectMapper) {
        this.store = store;
        this.provider = provider;
        this.orderNotifier = orderNotifier;
        this.objectMapper = objectMapper;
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
        if (provider.isEmpty()) {
            // 409, not 503: order-service reads 5xx as "the QR may exist" and keeps the attempt open, which would
            // block cash on the order. A 4xx makes it close the attempt as NOT_CREATED.
            throw DomainException.conflict("QR_INTEGRATION_UNAVAILABLE",
                    "Chưa cấu hình nhà cung cấp thanh toán QR.");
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
        PaymentProviderPort acquirer = provider.orElse(null);
        if (acquirer == null || !acquirer.name().equalsIgnoreCase(providerName)) {
            return new WebhookResult(404, "UNKNOWN_PROVIDER", null, null);
        }
        if (!acquirer.verifySignature(rawBody, signature)) {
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
        Applied applied = store.applyProviderResult(acquirer.name(), event, rawBody);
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

    /** Body of a provider callback. */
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
