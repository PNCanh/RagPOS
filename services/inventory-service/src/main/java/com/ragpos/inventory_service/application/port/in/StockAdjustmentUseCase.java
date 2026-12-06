package com.ragpos.inventory_service.application.port.in;

import com.ragpos.inventory_service.application.query.PageResult;
import com.ragpos.inventory_service.application.query.StockAdjustmentResult;
import com.ragpos.inventory_service.application.query.StockAdjustmentView;
import com.ragpos.inventory_service.domain.model.AdjustmentStatus;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * FR-INV05: a warehouse user asks for a count's delta to be applied; someone else approves. Approval adds the
 * delta to the S current at approval time (not the counted quantity), as one ADJUSTMENT ledger row.
 */
public interface StockAdjustmentUseCase {

    /**
     * Either {@code countId} (delta taken from that count) or {@code productId} + {@code delta} (an implicit count
     * of the current S is recorded). {@code supersedesId} names the product's PENDING request this one replaces.
     */
    record RequestCommand(UUID countId, UUID productId, BigDecimal delta, String reason, UUID supersedesId) {
    }

    StockAdjustmentView request(UUID tenantId, UUID actorUserId, RequestCommand command);

    /** Idempotent: an already approved request is returned unchanged. The approver must differ from the requester. */
    StockAdjustmentResult approve(UUID tenantId, UUID actorUserId, UUID adjustmentId, String note);

    StockAdjustmentView reject(UUID tenantId, UUID actorUserId, UUID adjustmentId, String note);

    StockAdjustmentView get(UUID tenantId, UUID adjustmentId);

    PageResult<StockAdjustmentView> list(UUID tenantId, AdjustmentStatus status, UUID productId, int page, int size);
}
