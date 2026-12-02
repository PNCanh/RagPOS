package com.ragpos.inventory_service.adapter.in.web.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record InitializeBalanceRequest(
        @NotNull(message = "Thiếu mã sản phẩm.") UUID productId,
        @NotBlank(message = "Thiếu đơn vị tính.") String unitCode,
        @Min(value = 0, message = "Độ chính xác từ 0 đến 3.") @Max(value = 3, message = "Độ chính xác từ 0 đến 3.") int quantityScale
) {
}
