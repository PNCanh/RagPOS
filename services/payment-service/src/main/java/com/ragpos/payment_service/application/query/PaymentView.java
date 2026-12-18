package com.ragpos.payment_service.application.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Read model of one {@code payments} row (cash or QR). */
public record PaymentView(UUID paymentId, UUID tenantId, UUID orderId, String method, String status,
                          BigDecimal amount, String currency, BigDecimal cashReceived, String providerName,
                          String providerTransactionId, String qrPayload, Instant expiresAt, Instant paidAt,
                          Instant createdAt) {
}
