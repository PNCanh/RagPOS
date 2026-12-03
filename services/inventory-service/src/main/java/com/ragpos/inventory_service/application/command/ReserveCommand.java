package com.ragpos.inventory_service.application.command;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Sales asks to hold every line of one confirmed order (all-or-nothing). */
public record ReserveCommand(UUID orderId, List<Line> lines) {

    public record Line(UUID orderItemId, UUID productId, BigDecimal quantity) {
    }
}
