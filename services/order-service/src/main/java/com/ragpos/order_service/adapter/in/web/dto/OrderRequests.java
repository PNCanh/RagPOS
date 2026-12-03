package com.ragpos.order_service.adapter.in.web.dto;

import com.ragpos.order_service.domain.model.DiscountType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.UUID;

public final class OrderRequests {

    private OrderRequests() {
    }

    public record AddItem(@NotNull(message = "Thiếu mã sản phẩm.") UUID productId,
                          @NotNull(message = "Thiếu số lượng.") BigDecimal quantity) {
    }

    public record UpdateItem(@NotNull(message = "Thiếu số lượng.") BigDecimal quantity) {
    }

    public record ApplyDiscount(@NotNull(message = "Thiếu loại giảm giá.") DiscountType type,
                                @NotNull(message = "Thiếu giá trị giảm giá.") BigDecimal value) {
    }

    public record SetCustomer(UUID customerId) {
    }

    public record Confirm(BigDecimal expectedTotal) {
    }

    public record StartPayment(@NotNull(message = "Thiếu phương thức thanh toán.") String method, BigDecimal cashReceived) {
    }

    public record PaymentResult(@NotNull(message = "Thiếu mã thanh toán.") UUID paymentId,
                                @NotNull(message = "Thiếu trạng thái thanh toán.") String status) {
    }

    public record Cancel(@NotBlank(message = "Nhập lý do hủy đơn.") String reason) {
    }

    public record SetPolicy(@NotNull(message = "Thiếu tỷ lệ giảm tối đa.") BigDecimal maxPercent, BigDecimal maxAmount) {
    }
}
