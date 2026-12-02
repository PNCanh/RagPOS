package com.ragpos.inventory_service.application.port.in;

import com.ragpos.inventory_service.application.query.BalanceView;

import java.math.BigDecimal;
import java.util.UUID;

/** FR-INV06 (minimum threshold) and the balance bootstrap used by Product Service on product creation. */
public interface BalanceAdminUseCase {

    /** Creates the S=0 row for a new product; returns the existing row when called again with the same product. */
    BalanceView initializeBalance(UUID tenantId, UUID productId, String unitCode, int quantityScale);

    /** Sets or clears (null) the low-stock threshold without touching S or R. */
    BalanceView setMinimumQuantity(UUID tenantId, UUID productId, BigDecimal minimumQuantity);
}
