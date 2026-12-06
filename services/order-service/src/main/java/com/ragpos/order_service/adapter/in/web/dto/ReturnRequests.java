package com.ragpos.order_service.adapter.in.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Request bodies of /api/returns and /internal/returns. */
public final class ReturnRequests {

    private ReturnRequests() {
    }

    public record Line(@NotNull(message = "Thiếu dòng hàng.") UUID orderItemId,
                       @NotNull(message = "Thiếu số lượng.") BigDecimal quantity) {
    }

    public record CreateReturn(@NotNull(message = "Thiếu mã đơn hàng.") UUID orderId,
                               @NotBlank(message = "Nhập lý do trả hàng.") String reason,
                               @NotEmpty(message = "Chọn ít nhất một dòng hàng.") List<@Valid Line> items) {
    }

    /** Omit items to approve exactly what was requested. */
    public record ApproveReturn(List<@Valid Line> items, String note) {
    }

    public record RejectReturn(@NotBlank(message = "Nhập lý do từ chối.") String reason) {
    }

    public record RefundResult(@NotNull(message = "Thiếu mã hoàn tiền.") UUID refundId,
                               @NotBlank(message = "Thiếu trạng thái hoàn tiền.") String status) {
    }

    public record ReceivedLine(@NotNull(message = "Thiếu dòng trả hàng.") UUID returnItemId,
                               @NotNull(message = "Thiếu số lượng đã nhận.") BigDecimal receivedQuantity) {
    }

    public record StockReceived(@NotEmpty(message = "Thiếu dòng đã nhận.") List<@Valid ReceivedLine> items, UUID stockOperationId) {
    }
}
