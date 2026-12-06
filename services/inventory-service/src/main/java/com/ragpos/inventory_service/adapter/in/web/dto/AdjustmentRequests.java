package com.ragpos.inventory_service.adapter.in.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.UUID;

/** Bodies of /api/inventory/adjustments (FR-INV05). */
public final class AdjustmentRequests {

    private AdjustmentRequests() {
    }

    /** Give {@code countId} (delta from the count) or {@code productId} + {@code delta}. */
    public record Create(UUID countId,
                         UUID productId,
                         BigDecimal delta,
                         @NotBlank(message = "Yêu cầu điều chỉnh phải có lý do.") @Size(max = 500, message = "Lý do tối đa 500 ký tự.") String reason,
                         UUID supersedesId) {
    }

    public record Decision(@Size(max = 500, message = "Ghi chú tối đa 500 ký tự.") String note) {
    }
}
