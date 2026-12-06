package com.ragpos.payment_service.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Every provider callback is stored before it is applied (SRS 5.2.6.4); the provider event id deduplicates retries. */
@Entity
@Table(name = "payment_notifications")
public class PaymentNotificationEntity {

    @Id
    @Column(name = "notification_id", nullable = false, updatable = false)
    private UUID notificationId;

    @Column(name = "tenant_id")
    private UUID tenantId;

    @Column(name = "payment_id")
    private UUID paymentId;

    @Column(name = "refund_id")
    private UUID refundId;

    @Column(name = "provider_name", nullable = false, length = 60)
    private String providerName;

    @Column(name = "provider_event_id", length = 150)
    private String providerEventId;

    @Column(name = "notification_type", nullable = false, length = 20)
    private String notificationType;

    @Column(name = "verified", nullable = false)
    private boolean verified;

    @Column(name = "processing_status", nullable = false, length = 15)
    private String processingStatus;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> payload;

    @Column(name = "error_message", columnDefinition = "text")
    private String errorMessage;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    @Column(name = "processed_at")
    private Instant processedAt;

    public static PaymentNotificationEntity received(String providerName, String providerEventId, String type,
                                                     boolean verified, Map<String, Object> payload) {
        PaymentNotificationEntity n = new PaymentNotificationEntity();
        n.notificationId = UUID.randomUUID();
        n.providerName = providerName;
        n.providerEventId = providerEventId;
        n.notificationType = type;
        n.verified = verified;
        n.processingStatus = "RECEIVED";
        n.payload = payload;
        n.receivedAt = Instant.now();
        return n;
    }

    public void attach(PaymentEntity payment) {
        this.tenantId = payment.getTenantId();
        this.paymentId = payment.getPaymentId();
    }

    public void finish(String status, String errorMessage) {
        this.processingStatus = status;
        this.errorMessage = errorMessage;
        this.processedAt = Instant.now();
    }

    public UUID getNotificationId() {
        return notificationId;
    }

    public UUID getTenantId() {
        return tenantId;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public UUID getRefundId() {
        return refundId;
    }

    public String getProviderName() {
        return providerName;
    }

    public String getProviderEventId() {
        return providerEventId;
    }

    public String getNotificationType() {
        return notificationType;
    }

    public boolean isVerified() {
        return verified;
    }

    public String getProcessingStatus() {
        return processingStatus;
    }

    public Map<String, Object> getPayload() {
        return payload;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }

    public Instant getProcessedAt() {
        return processedAt;
    }
}
