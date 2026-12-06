package com.ragpos.payment_service.adapter.in.web.dto;

import com.ragpos.payment_service.domain.model.PaymentMethod;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public final class PaymentRequests {

    private PaymentRequests() {
    }

    public record CreatePayment(@NotNull(message = "Thiếu mã đơn hàng.") UUID orderId,
                                @NotNull(message = "Thiếu phương thức thanh toán.") PaymentMethod method,
                                @NotNull(message = "Thiếu số tiền.") BigDecimal amount,
                                String currency,
                                BigDecimal cashReceived) {
    }

    public record RefundItem(@NotNull UUID orderItemId, UUID returnItemId, @NotNull UUID productId,
                             BigDecimal returnedQuantity, @NotNull BigDecimal allocatedAmount) {
    }

    public record CreateRefund(UUID returnId,
                               @NotNull(message = "Thiếu số tiền hoàn.") BigDecimal amount,
                               String currency,
                               @NotBlank(message = "Thiếu lý do hoàn tiền.") String reason,
                               List<RefundItem> items) {
    }

    /** Body of a provider callback (also produced by the mock confirm/fail endpoints). */
    public record WebhookEvent(String eventId, String transactionId, String status, BigDecimal amount, String currency,
                               String paidAt) {
    }
}
