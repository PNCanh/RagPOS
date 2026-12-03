package com.ragpos.payment_service.application.port.out;

import java.util.UUID;

/** Sales (order-service): told when a collection for one of its orders ends. Best effort; Sales also polls. */
public interface SalesPort {

    /** {@code status} is SUCCEEDED, FAILED or EXPIRED. Never throws: a failed delivery is logged and left to Sales' poll. */
    void notifyResult(UUID tenantId, UUID orderId, UUID paymentId, String status);

    /** The refund for a return request ended: {@code status} is SUCCEEDED or FAILED. Never throws. */
    void notifyRefundResult(UUID tenantId, UUID returnId, UUID refundId, String status);
}
