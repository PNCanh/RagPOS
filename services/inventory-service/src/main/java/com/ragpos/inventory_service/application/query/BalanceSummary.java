package com.ragpos.inventory_service.application.query;

import java.math.BigDecimal;

/** Figures for the inventory overview cards. */
public record BalanceSummary(long productCount, BigDecimal reservedTotal, long lowStockCount) {
}
