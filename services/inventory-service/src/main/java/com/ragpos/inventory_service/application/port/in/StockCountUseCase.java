package com.ragpos.inventory_service.application.port.in;

import com.ragpos.inventory_service.application.query.PageResult;
import com.ragpos.inventory_service.application.query.StockCountView;

import java.math.BigDecimal;
import java.util.UUID;

/** FR-INV04: record a physical count against the current S. A count never changes S by itself. */
public interface StockCountUseCase {

    /** Stores S and the balance version at the moment of counting (cutoff) and the resulting delta. */
    StockCountView count(UUID tenantId, UUID actorUserId, UUID productId, BigDecimal countedQuantity, String note);

    PageResult<StockCountView> list(UUID tenantId, UUID productId, int page, int size);
}
