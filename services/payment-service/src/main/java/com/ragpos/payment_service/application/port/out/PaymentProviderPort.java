package com.ragpos.payment_service.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Gateway abstraction (decision: mock VietQR for the demo, VNPay/NAPAS pluggable later).
 * Callbacks reach {@code POST /api/payments/webhooks/{provider}} signed with {@link #sign(String)}.
 */
public interface PaymentProviderPort {

    String name();

    record QrSession(String transactionId, String qrPayload, Instant expiresAt) {
    }

    QrSession createQrSession(UUID paymentId, UUID orderId, BigDecimal amount, String currency);

    boolean verifySignature(String rawBody, String signature);

    String sign(String rawBody);

    record RefundOutcome(boolean succeeded, String providerRefundId, String failureReason) {
    }

    RefundOutcome refund(UUID refundId, BigDecimal amount, String currency, String providerTransactionId);
}
