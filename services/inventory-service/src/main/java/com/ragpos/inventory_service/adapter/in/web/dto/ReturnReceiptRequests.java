package com.ragpos.inventory_service.adapter.in.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Bodies of /api/inventory/return-receipts. */
public final class ReturnReceiptRequests {

    private ReturnReceiptRequests() {
    }

    public record Line(@NotNull(message = "Thiếu dòng trả hàng.") UUID returnItemId,
                       @NotNull(message = "Thiếu số lượng còn bán được.") @PositiveOrZero(message = "Số lượng không được âm.") BigDecimal sellableQuantity,
                       @NotNull(message = "Thiếu số lượng hư hỏng.") @PositiveOrZero(message = "Số lượng không được âm.") BigDecimal damagedQuantity,
                       @Size(max = 500, message = "Ghi chú tình trạng tối đa 500 ký tự.") String conditionNote) {
    }

    public record Create(@NotNull(message = "Thiếu mã yêu cầu trả hàng.") UUID returnId,
                         @Size(max = 500, message = "Ghi chú tối đa 500 ký tự.") String note,
                         @NotEmpty(message = "Chọn ít nhất một dòng hàng.") List<@Valid Line> items) {
    }
}
