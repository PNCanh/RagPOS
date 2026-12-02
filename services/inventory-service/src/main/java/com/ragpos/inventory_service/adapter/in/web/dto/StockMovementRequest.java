package com.ragpos.inventory_service.adapter.in.web.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.UUID;

/** Body of POST /api/inventory/stock-in and /stock-out. The reason is mandatory for stock-out (FR-INV03). */
public record StockMovementRequest(
        @NotNull(message = "Thiếu mã sản phẩm.") UUID productId,
        @NotNull(message = "Thiếu số lượng.") @Positive(message = "Số lượng phải lớn hơn 0.") BigDecimal quantity,
        @Size(max = 500, message = "Lý do tối đa 500 ký tự.") String reason
) {
}
