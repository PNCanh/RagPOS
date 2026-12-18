package com.ragpos.payment_service.application.query;

import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** Body returned to the provider; {@code httpStatus} is the HTTP status of the response. */
public record WebhookResult(@JsonIgnore int httpStatus, String code, UUID paymentId, String status) {
}
