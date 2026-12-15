package com.ragpos.product_service.adapter.in.web;

import com.ragpos.product_service.domain.model.RejectionClass;
import java.time.Instant;
import java.util.Map;

public record ApiErrorResponse(
		Instant timestamp,
		int status,
		String code,
		RejectionClass rejectionClass,
		String message,
		Map<String, String> fieldErrors) {
}
