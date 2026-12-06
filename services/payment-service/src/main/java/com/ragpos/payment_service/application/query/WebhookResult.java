package com.ragpos.payment_service.application.query;

import java.util.UUID;

/**
 * Outcome of one provider callback. The notification row is always committed, so rejections are
 * returned as data (not thrown) and mapped to an HTTP status by the controller.
 */
public record WebhookResult(int httpStatus, String code, UUID paymentId, String paymentStatus) {
}
