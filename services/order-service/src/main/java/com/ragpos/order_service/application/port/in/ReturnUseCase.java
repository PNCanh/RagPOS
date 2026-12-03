package com.ragpos.order_service.application.port.in;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.order_service.application.query.PageResult;
import com.ragpos.order_service.application.query.ReturnView;
import com.ragpos.order_service.domain.model.ReturnStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** FR-POS11: returns on completed orders, approval with a refund, and the two settlement callbacks. */
public interface ReturnUseCase {

    record ReturnLine(UUID orderItemId, BigDecimal quantity) {
    }

    record ReceivedLine(UUID returnItemId, BigDecimal receivedQuantity) {
    }

    record ReturnFilter(UUID orderId, ReturnStatus status, int page, int size) {
    }

    /** Files a request on a sold order; each line may not exceed what is sold minus what earlier requests already claim. */
    ReturnView create(AuthenticatedPrincipal actor, UUID orderId, String reason, List<ReturnLine> lines);

    /**
     * Approves with the given quantities (null or empty = as requested), prorates the refund over the line totals and asks
     * Payment to refund it. The order moves to RETURN_PROCESSING.
     */
    ReturnView approve(AuthenticatedPrincipal actor, UUID returnId, List<ReturnLine> approvedLines, String note);

    ReturnView reject(AuthenticatedPrincipal actor, UUID returnId, String reason);

    ReturnView get(UUID tenantId, UUID returnId);

    PageResult<ReturnView> list(UUID tenantId, ReturnFilter filter);

    /** Payment reports the refund's outcome (SUCCEEDED or FAILED); idempotent. */
    ReturnView applyRefundResult(UUID tenantId, UUID returnId, UUID refundId, String status);

    /** Inventory reports the quantities received back so far, per return line (cumulative); idempotent. */
    ReturnView applyStockReceived(UUID tenantId, UUID returnId, List<ReceivedLine> lines, UUID stockOperationId);
}
