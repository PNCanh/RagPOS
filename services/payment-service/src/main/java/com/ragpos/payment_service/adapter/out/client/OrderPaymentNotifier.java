package com.ragpos.payment_service.adapter.out.client;

import java.time.Instant;
import java.util.UUID;

import com.ragpos.common.client.InternalRestClientFactory;
import com.ragpos.payment_service.application.command.QrPayments;
import com.ragpos.payment_service.application.query.PaymentView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Tells Sales about a final QR state, called only after the payment row is committed.
 * {@code POST {ORDER_SERVICE_URL}/internal/orders/{orderId}/payment-result} with the shared internal secret.
 * Failures are logged and dropped: Sales polls {@code /internal/qr-payments/{id}} to reconcile.
 */
@Component
class OrderPaymentNotifier implements QrPayments.OrderNotifier {

    private static final Logger log = LoggerFactory.getLogger(OrderPaymentNotifier.class);

    private final RestClient client;

    OrderPaymentNotifier(InternalRestClientFactory clients, @Value("${ragpos.clients.order-url:}") String orderUrl) {
        this.client = orderUrl == null || orderUrl.isBlank() ? null : clients.forBaseUrl(orderUrl);
    }

    @Override
    public void paymentResult(PaymentView payment) {
        if (client == null) {
            log.warn("ORDER_SERVICE_URL is not configured; payment result not pushed: payment={} order={} status={}",
                    payment.paymentId(), payment.orderId(), payment.status());
            return;
        }
        try {
            String[] headers = InternalRestClientFactory.tenantHeaders(payment.tenantId(), null);
            client.post().uri("/internal/orders/{orderId}/payment-result", payment.orderId())
                    .headers(h -> {
                        for (int i = 0; i < headers.length; i += 2) {
                            h.set(headers[i], headers[i + 1]);
                        }
                    })
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new PaymentResult(payment.paymentId(), payment.status(), payment.paidAt()))
                    .retrieve().toBodilessEntity();
        } catch (RuntimeException ex) {
            log.warn("Payment result push to order-service failed (order will reconcile): payment={} order={} status={}: {}",
                    payment.paymentId(), payment.orderId(), payment.status(), ex.toString());
        }
    }

    record PaymentResult(UUID paymentId, String status, Instant paidAt) {
    }
}
