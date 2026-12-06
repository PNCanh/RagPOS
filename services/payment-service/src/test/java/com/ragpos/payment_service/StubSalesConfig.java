package com.ragpos.payment_service;

import com.ragpos.payment_service.application.port.out.SalesPort;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Records what Payment tells Sales instead of calling order-service over HTTP. */
@TestConfiguration
public class StubSalesConfig {

    public record Notification(UUID tenantId, UUID orderId, UUID paymentId, String status) {
    }

    public record RefundNotification(UUID tenantId, UUID returnId, UUID refundId, String status) {
    }

    public static class RecordingSalesPort implements SalesPort {
        public final List<Notification> sent = new ArrayList<>();
        public final List<RefundNotification> refunds = new ArrayList<>();

        @Override
        public void notifyResult(UUID tenantId, UUID orderId, UUID paymentId, String status) {
            sent.add(new Notification(tenantId, orderId, paymentId, status));
        }

        @Override
        public void notifyRefundResult(UUID tenantId, UUID returnId, UUID refundId, String status) {
            refunds.add(new RefundNotification(tenantId, returnId, refundId, status));
        }

        public List<Notification> forOrder(UUID orderId) {
            return sent.stream().filter(n -> n.orderId().equals(orderId)).toList();
        }
    }

    @Bean
    @Primary
    RecordingSalesPort recordingSalesPort() {
        return new RecordingSalesPort();
    }
}
