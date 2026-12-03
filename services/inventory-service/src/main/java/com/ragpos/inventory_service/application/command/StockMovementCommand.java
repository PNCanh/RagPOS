package com.ragpos.inventory_service.application.command;

import java.math.BigDecimal;
import java.util.UUID;

/** One manual stock movement requested by a warehouse user. */
public record StockMovementCommand(UUID productId, BigDecimal quantity, String reason) {
}
