package com.ragpos.inventory_service.application.port.in;

import com.ragpos.inventory_service.application.query.PageResult;
import com.ragpos.inventory_service.application.query.ReturnReceiptView;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** FR-INV10: goods of an approved Sales return come back; only the sellable part re-enters S. */
public interface ReturnReceiptUseCase {

    /** Received = sellable + damaged. */
    record ReceiptLine(UUID returnItemId, BigDecimal sellableQuantity, BigDecimal damagedQuantity, String conditionNote) {
    }

    /** Drafts a receipt against an approved return; every line is checked against what Sales still allows back. */
    ReturnReceiptView create(UUID tenantId, UUID actorUserId, UUID returnId, String note, List<ReceiptLine> lines);

    /** Books RETURN_IN for the sellable quantities and tells Sales the cumulative received quantities. Idempotent. */
    ReturnReceiptView confirm(UUID tenantId, UUID actorUserId, UUID receiptId);

    ReturnReceiptView get(UUID tenantId, UUID receiptId);

    PageResult<ReturnReceiptView> list(UUID tenantId, UUID returnId, int page, int size);
}
