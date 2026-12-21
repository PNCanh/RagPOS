package com.ragpos.payment_service.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * QR acquirer abstraction; no implementation is bundled (the POS collects cash only). Provider callbacks reach
 * {@code POST /api/payments/webhooks/{provider}} signed with HMAC-SHA256 over the raw body.
 */
public interface PaymentProviderPort {

    String name();

    QrSession createQrSession(UUID paymentId, UUID orderId, BigDecimal amount, String currency);

    /** False when the secret is not configured, the signature is missing or it does not match. */
    boolean verifySignature(String rawBody, String signature);

    record QrSession(String transactionId, String qrPayload, Instant expiresAt) {
    }
}
