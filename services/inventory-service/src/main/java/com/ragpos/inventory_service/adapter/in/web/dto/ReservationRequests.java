package com.ragpos.inventory_service.adapter.in.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public final class ReservationRequests {

    private ReservationRequests() {
    }

    public record Reserve(@NotNull UUID orderId, @NotEmpty List<@Valid Line> lines) {
    }

    public record Line(@NotNull UUID orderItemId, @NotNull UUID productId, @NotNull BigDecimal quantity) {
    }

    public record Release(String reason) {
    }

    public record Commit(UUID orderId) {
    }
}
