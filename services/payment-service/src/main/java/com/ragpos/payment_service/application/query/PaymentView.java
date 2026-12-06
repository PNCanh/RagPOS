package com.ragpos.payment_service.application.query;

import com.ragpos.payment_service.adapter.out.persistence.entity.PaymentEntity;
import com.ragpos.payment_service.domain.model.PaymentMethod;
import com.ragpos.payment_service.domain.model.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PaymentView(
        UUID paymentId,
        UUID orderId,
        PaymentMethod method,
        PaymentStatus status,
        BigDecimal amount,
        String currency,
        BigDecimal cashReceived,
        BigDecimal cashChange,
        String providerName,
        String providerTransactionId,
        String qrPayload,
        Instant expiresAt,
        Instant paidAt,
        BigDecimal refundedAmount,
        BigDecimal refundReservedAmount,
        UUID initiatedBy,
        UUID confirmedBy,
        Instant createdAt,
        Instant updatedAt
) {
    public static PaymentView of(PaymentEntity p) {
        return new PaymentView(p.getPaymentId(), p.getOrderId(), p.getMethod(), p.getStatus(), p.getAmount(), p.getCurrency(),
                p.getCashReceived(), p.getCashChange(), p.getProviderName(), p.getProviderTransactionId(), p.getQrPayload(),
                p.getExpiresAt(), p.getPaidAt(), p.getRefundedAmount(), p.getRefundReservedAmount(), p.getInitiatedBy(),
                p.getConfirmedBy(), p.getCreatedAt(), p.getUpdatedAt());
    }
}
