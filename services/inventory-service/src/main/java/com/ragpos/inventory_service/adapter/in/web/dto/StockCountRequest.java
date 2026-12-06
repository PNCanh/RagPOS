package com.ragpos.inventory_service.adapter.in.web.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.UUID;

/** Body of POST /api/inventory/counts (FR-INV04). */
public record StockCountRequest(
        @NotNull(message = "Thiếu mã sản phẩm.") UUID productId,
        @NotNull(message = "Thiếu số lượng thực đếm.") @PositiveOrZero(message = "Số lượng thực đếm không được âm.") BigDecimal countedQuantity,
        @Size(max = 500, message = "Ghi chú tối đa 500 ký tự.") String note
) {
}
