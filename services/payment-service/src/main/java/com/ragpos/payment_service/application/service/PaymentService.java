package com.ragpos.payment_service.application.service;

import com.ragpos.common.idempotency.IdempotencyService;
import com.ragpos.common.idempotency.IdempotentRequest;
import com.ragpos.common.money.MoneyMath;
import com.ragpos.common.web.DomainException;
import com.ragpos.payment_service.adapter.in.web.dto.PaymentRequests.CreatePayment;
import com.ragpos.payment_service.adapter.in.web.dto.PaymentRequests.WebhookEvent;
import com.ragpos.payment_service.adapter.out.persistence.entity.PaymentEntity;
import com.ragpos.payment_service.adapter.out.persistence.entity.PaymentNotificationEntity;
import com.ragpos.payment_service.adapter.out.persistence.repository.PaymentNotificationRepository;
import com.ragpos.payment_service.adapter.out.persistence.repository.PaymentRepository;
import com.ragpos.payment_service.application.port.out.PaymentProviderPort;
import com.ragpos.payment_service.application.query.PaymentView;
import com.ragpos.payment_service.application.query.WebhookResult;
import com.ragpos.payment_service.configuration.PaymentProperties;
import com.ragpos.payment_service.domain.model.PaymentMethod;
import com.ragpos.payment_service.domain.model.PaymentStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.core.type.TypeReference;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** FR-POS07 collection side: cash confirmed at the counter, QR settled by a signed provider callback. */
@Service
public class PaymentService {

    private final PaymentRepository payments;
    private final PaymentNotificationRepository notifications;
    private final PaymentProviderPort provider;
    private final IdempotencyService idempotency;
    private final PaymentProperties properties;
    private final ObjectMapper objectMapper;
    private final SalesNotifier salesNotifier;

    public PaymentService(PaymentRepository payments, PaymentNotificationRepository notifications, PaymentProviderPort provider,
                          IdempotencyService idempotency, PaymentProperties properties, ObjectMapper objectMapper,
                          SalesNotifier salesNotifier) {
        this.payments = payments;
        this.notifications = notifications;
        this.provider = provider;
        this.idempotency = idempotency;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.salesNotifier = salesNotifier;
    }

    public record CreatedPayment(UUID paymentId) {
    }

    @Transactional
    public PaymentView create(UUID tenantId, UUID actorId, CreatePayment request, String idempotencyKey, String sourceService) {
        if (actorId == null) {
            throw DomainException.badRequest("ACTOR_REQUIRED", "Thiếu người thực hiện thanh toán.");
        }
        if (request.amount() == null || request.amount().signum() <= 0) {
            throw DomainException.badRequest("INVALID_AMOUNT", "Số tiền thanh toán phải lớn hơn 0.");
        }
        BigDecimal amount = MoneyMath.money(request.amount());
        String currency = request.currency() == null || request.currency().isBlank() ? "VND" : request.currency().trim().toUpperCase();
        String key = idempotencyKey == null || idempotencyKey.isBlank() ? UUID.randomUUID().toString() : idempotencyKey.trim();
        IdempotentRequest op = new IdempotentRequest(tenantId, "PAYMENT_CREATE", key,
                idempotency.hash(actorId, Map.of("orderId", request.orderId().toString(), "method", request.method().name(),
                        "amount", amount.toPlainString(), "currency", currency)), actorId, sourceService);
        CreatedPayment created = idempotency.execute(op, CreatedPayment.class, operationId -> {
            if (payments.existsByTenantIdAndOrderIdAndPaidAtIsNotNull(tenantId, request.orderId())) {
                throw DomainException.conflict("PAYMENT_ALREADY_COLLECTED", "Đơn hàng này đã được thu tiền.");
            }
            for (PaymentEntity open : payments.findByTenantIdAndOrderIdOrderByCreatedAtDesc(tenantId, request.orderId())) {
                if (open.getStatus() != PaymentStatus.PENDING) {
                    continue;
                }
                boolean reusable = open.getMethod() == PaymentMethod.QR && request.method() == PaymentMethod.QR
                        && open.getAmount().compareTo(amount) == 0 && open.getCurrency().equals(currency)
                        && open.getExpiresAt() != null && open.getExpiresAt().isAfter(Instant.now());
                if (reusable) {
                    return new CreatedPayment(open.getPaymentId());
                }
                open.setStatus(PaymentStatus.EXPIRED);
                payments.saveAndFlush(open);
            }
            PaymentEntity payment = new PaymentEntity();
            payment.setPaymentId(UUID.randomUUID());
            payment.setTenantId(tenantId);
            payment.setOrderId(request.orderId());
            payment.setInitiatedBy(actorId);
            payment.setMethod(request.method());
            payment.setAmount(amount);
            payment.setCurrency(currency);
            if (request.method() == PaymentMethod.CASH) {
                BigDecimal received = request.cashReceived() == null ? null : MoneyMath.money(request.cashReceived());
                if (received == null || received.compareTo(amount) < 0) {
                    throw DomainException.badRequest("CASH_INSUFFICIENT", "Tiền khách đưa phải lớn hơn hoặc bằng số tiền phải thu.");
                }
                payment.setCashReceived(received);
                payment.setConfirmedBy(actorId);
                payment.setStatus(PaymentStatus.SUCCEEDED);
                payment.setPaidAt(Instant.now());
                salesNotifier.afterCommit(payment);
            } else {
                PaymentProviderPort.QrSession session = provider.createQrSession(payment.getPaymentId(), request.orderId(), amount, currency);
                payment.setProviderName(provider.name());
                payment.setProviderTransactionId(session.transactionId());
                payment.setQrPayload(session.qrPayload());
                payment.setExpiresAt(session.expiresAt());
                payment.setStatus(PaymentStatus.PENDING);
            }
            payments.saveAndFlush(payment);
            return new CreatedPayment(payment.getPaymentId());
        });
        return get(tenantId, created.paymentId());
    }

    @Transactional
    public PaymentView get(UUID tenantId, UUID paymentId) {
        PaymentEntity payment = payments.findByTenantIdAndPaymentId(tenantId, paymentId)
                .orElseThrow(() -> DomainException.notFound("PAYMENT_NOT_FOUND", "Không tìm thấy giao dịch thanh toán."));
        if (payment.getStatus() == PaymentStatus.PENDING && payment.getExpiresAt() != null && payment.getExpiresAt().isBefore(Instant.now())) {
            payment.setStatus(PaymentStatus.EXPIRED);
            payments.saveAndFlush(payment);
            salesNotifier.afterCommit(payment);
        }
        return PaymentView.of(payment);
    }

    @Transactional(readOnly = true)
    public List<PaymentView> byOrder(UUID tenantId, UUID orderId) {
        return payments.findByTenantIdAndOrderIdOrderByCreatedAtDesc(tenantId, orderId).stream().map(PaymentView::of).toList();
    }

    /** Sales cancels an order while its QR is still pending: the collection attempt closes as EXPIRED. */
    @Transactional
    public PaymentView expire(UUID tenantId, UUID paymentId) {
        PaymentEntity payment = payments.lockByTenantIdAndPaymentId(tenantId, paymentId)
                .orElseThrow(() -> DomainException.notFound("PAYMENT_NOT_FOUND", "Không tìm thấy giao dịch thanh toán."));
        if (payment.getStatus() == PaymentStatus.PENDING) {
            payment.setStatus(PaymentStatus.EXPIRED);
            payments.saveAndFlush(payment);
            salesNotifier.afterCommit(payment);
        } else if (payment.getStatus() != PaymentStatus.EXPIRED) {
            throw DomainException.conflict("PAYMENT_NOT_PENDING", "Giao dịch đã kết thúc (" + payment.getStatus() + "), không thể hủy.");
        }
        return PaymentView.of(payment);
    }

    @Transactional
    public int expireOverdue() {
        List<PaymentEntity> overdue = payments.findByStatusAndExpiresAtBefore(PaymentStatus.PENDING, Instant.now());
        overdue.forEach(p -> p.setStatus(PaymentStatus.EXPIRED));
        payments.saveAllAndFlush(overdue);
        overdue.forEach(salesNotifier::afterCommit);
        return overdue.size();
    }

    /** Applies a provider callback; every callback is stored first, then applied at most once per provider event id. */
    @Transactional
    public WebhookResult handleWebhook(String providerName, String rawBody, String signature) {
        if (!provider.name().equalsIgnoreCase(providerName)) {
            return new WebhookResult(404, "UNKNOWN_PROVIDER", null, null);
        }
        boolean verified = provider.verifySignature(rawBody, signature);
        Map<String, Object> payload;
        WebhookEvent event;
        try {
            payload = objectMapper.readValue(rawBody, new TypeReference<LinkedHashMap<String, Object>>() {
            });
            event = objectMapper.readValue(rawBody, WebhookEvent.class);
        } catch (RuntimeException ex) {
            return new WebhookResult(400, "MALFORMED_PAYLOAD", null, null);
        }
        if (event.eventId() != null) {
            var existing = notifications.findByProviderNameAndProviderEventId(provider.name(), event.eventId());
            if (existing.isPresent()) {
                return new WebhookResult(200, "DUPLICATE_IGNORED", existing.get().getPaymentId(), null);
            }
        }
        PaymentNotificationEntity notification = PaymentNotificationEntity.received(provider.name(), event.eventId(), "PAYMENT_RESULT", verified, payload);
        if (!verified) {
            notification.finish("REJECTED", "INVALID_SIGNATURE");
            notifications.saveAndFlush(notification);
            return new WebhookResult(401, "INVALID_SIGNATURE", null, null);
        }
        PaymentEntity payment = event.transactionId() == null ? null
                : payments.lockByProviderTransaction(provider.name(), event.transactionId()).orElse(null);
        if (payment == null) {
            notification.finish("REJECTED", "UNKNOWN_TRANSACTION");
            notifications.saveAndFlush(notification);
            return new WebhookResult(404, "UNKNOWN_TRANSACTION", null, null);
        }
        notification.attach(payment);
        if (payment.getStatus() != PaymentStatus.PENDING) {
            notification.finish("REJECTED", "PAYMENT_NOT_PENDING");
            notifications.saveAndFlush(notification);
            return new WebhookResult(200, "PAYMENT_NOT_PENDING", payment.getPaymentId(), payment.getStatus().name());
        }
        if (event.amount() == null || MoneyMath.money(event.amount()).compareTo(payment.getAmount()) != 0
                || (event.currency() != null && !event.currency().equalsIgnoreCase(payment.getCurrency()))) {
            notification.finish("REJECTED", "AMOUNT_MISMATCH");
            notifications.saveAndFlush(notification);
            return new WebhookResult(409, "AMOUNT_MISMATCH", payment.getPaymentId(), payment.getStatus().name());
        }
        PaymentStatus target;
        try {
            target = PaymentStatus.valueOf(String.valueOf(event.status()).toUpperCase());
        } catch (IllegalArgumentException ex) {
            target = null;
        }
        if (target != PaymentStatus.SUCCEEDED && target != PaymentStatus.FAILED && target != PaymentStatus.EXPIRED) {
            notification.finish("REJECTED", "UNSUPPORTED_STATUS");
            notifications.saveAndFlush(notification);
            return new WebhookResult(400, "UNSUPPORTED_STATUS", payment.getPaymentId(), payment.getStatus().name());
        }
        payment.setStatus(target);
        if (target == PaymentStatus.SUCCEEDED) {
            Instant paidAt;
            try {
                paidAt = event.paidAt() == null ? Instant.now() : Instant.parse(event.paidAt());
            } catch (RuntimeException ex) {
                paidAt = Instant.now();
            }
            payment.setPaidAt(paidAt);
        }
        payments.saveAndFlush(payment);
        salesNotifier.afterCommit(payment);
        notification.finish("APPLIED", null);
        notifications.saveAndFlush(notification);
        return new WebhookResult(200, "APPLIED", payment.getPaymentId(), payment.getStatus().name());
    }

    /** Demo-only: fabricates and signs the provider callback that a real acquirer would send. */
    @Transactional
    public PaymentView simulateProviderResult(UUID tenantId, UUID paymentId, boolean success) {
        if (!properties.isMockEnabled()) {
            throw DomainException.notFound("MOCK_DISABLED", "Chế độ giả lập thanh toán đang tắt.");
        }
        PaymentEntity payment = payments.findByTenantIdAndPaymentId(tenantId, paymentId)
                .orElseThrow(() -> DomainException.notFound("PAYMENT_NOT_FOUND", "Không tìm thấy giao dịch thanh toán."));
        if (payment.getMethod() != PaymentMethod.QR) {
            throw DomainException.badRequest("NOT_QR", "Chỉ giả lập được giao dịch QR.");
        }
        if (payment.getStatus() != PaymentStatus.PENDING) {
            throw DomainException.conflict("PAYMENT_NOT_PENDING", "Giao dịch đã kết thúc (" + payment.getStatus() + ").");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", "mock-" + UUID.randomUUID());
        body.put("transactionId", payment.getProviderTransactionId());
        body.put("status", success ? "SUCCEEDED" : "FAILED");
        body.put("amount", payment.getAmount());
        body.put("currency", payment.getCurrency());
        body.put("paidAt", Instant.now().toString());
        String raw = objectMapper.writeValueAsString(body);
        WebhookResult result = handleWebhook(provider.name(), raw, provider.sign(raw));
        if (result.httpStatus() >= 400) {
            throw DomainException.conflict(result.code(), "Không áp dụng được kết quả giả lập: " + result.code());
        }
        return get(tenantId, paymentId);
    }
}
