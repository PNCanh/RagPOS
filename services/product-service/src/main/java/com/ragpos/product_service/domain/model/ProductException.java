package com.ragpos.product_service.domain.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

public class ProductException extends RuntimeException {

	private final HttpStatus status;
	private final String code;
	private final RejectionClass rejectionClass;
	private final Map<String, String> fieldErrors;

	public ProductException(
			HttpStatus status,
			String code,
			RejectionClass rejectionClass,
			String message,
			Map<String, String> fieldErrors) {
		super(message);
		this.status = status;
		this.code = code;
		this.rejectionClass = rejectionClass;
		this.fieldErrors = fieldErrors == null || fieldErrors.isEmpty()
				? Collections.emptyMap()
				: Collections.unmodifiableMap(new LinkedHashMap<>(fieldErrors));
	}

	public ProductException(HttpStatus status, String code, RejectionClass rejectionClass, String message) {
		this(status, code, rejectionClass, message, Collections.emptyMap());
	}

	public static ProductException badRequest(String code, String message) {
		return new ProductException(HttpStatus.BAD_REQUEST, code, RejectionClass.DEFINITIVE_BUSINESS_REJECTION, message);
	}

	public static ProductException badRequest(String code, String message, Map<String, String> fieldErrors) {
		return new ProductException(
				HttpStatus.BAD_REQUEST, code, RejectionClass.DEFINITIVE_BUSINESS_REJECTION, message, fieldErrors);
	}

	public static ProductException unauthorized(String code, String message) {
		return new ProductException(HttpStatus.UNAUTHORIZED, code, RejectionClass.AUTH_OR_PERMISSION, message);
	}

	public static ProductException forbidden(String code, String message) {
		return new ProductException(HttpStatus.FORBIDDEN, code, RejectionClass.AUTH_OR_PERMISSION, message);
	}

	public static ProductException notFound(String code, String message) {
		return new ProductException(HttpStatus.NOT_FOUND, code, RejectionClass.DEFINITIVE_BUSINESS_REJECTION, message);
	}

	public static ProductException conflict(String code, String message) {
		return new ProductException(HttpStatus.CONFLICT, code, RejectionClass.DEFINITIVE_BUSINESS_REJECTION, message);
	}

	public static ProductException idempotencyConflict(String message) {
		return new ProductException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", RejectionClass.IDEMPOTENCY_CONFLICT, message);
	}

	public static ProductException inProgress(String message) {
		return new ProductException(HttpStatus.CONFLICT, "IDEMPOTENCY_IN_PROGRESS", RejectionClass.IN_PROGRESS, message);
	}

	public static ProductException serviceUnavailable(String code, String message) {
		return new ProductException(HttpStatus.SERVICE_UNAVAILABLE, code, RejectionClass.TRANSIENT_OR_UNCERTAIN, message);
	}

	public HttpStatus status() {
		return status;
	}

	public String code() {
		return code;
	}

	public RejectionClass rejectionClass() {
		return rejectionClass;
	}

	public Map<String, String> fieldErrors() {
		return fieldErrors;
	}
}
