package com.ragpos.inventory_service.domain.model;

public enum RejectionClass {
	DEFINITIVE_BUSINESS_REJECTION,
	IDEMPOTENCY_CONFLICT,
	IN_PROGRESS,
	TRANSIENT_OR_UNCERTAIN,
	AUTH_OR_PERMISSION
}
