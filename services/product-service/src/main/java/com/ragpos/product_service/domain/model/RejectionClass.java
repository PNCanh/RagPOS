package com.ragpos.product_service.domain.model;

/**
 * Explicit error classification for G3 idempotency and recovery handling (V2-01, V3-02).
 * Clients must inspect this enum instead of guessing semantics from HTTP status codes.
 */
public enum RejectionClass {
	DEFINITIVE_BUSINESS_REJECTION,
	IDEMPOTENCY_CONFLICT,
	IN_PROGRESS,
	TRANSIENT_OR_UNCERTAIN,
	AUTH_OR_PERMISSION
}
