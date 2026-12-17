package com.ragpos.inventory_service.domain.model;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;

public class InventoryException extends RuntimeException {

	private final HttpStatus status;
	private final String code;
	private final RejectionClass rejectionClass;
	private final Map<String, String> fieldErrors;
	private final List<LineError> lineErrors;
	private final InitialStockEvidence evidence;

	public InventoryException(
			HttpStatus status,
			String code,
			RejectionClass rejectionClass,
			String message,
			Map<String, String> fieldErrors,
			List<LineError> lineErrors,
			InitialStockEvidence evidence) {
		super(message);
		this.status = status;
		this.code = code;
		this.rejectionClass = rejectionClass;
		this.fieldErrors = fieldErrors == null ? Collections.emptyMap() : Map.copyOf(fieldErrors);
		this.lineErrors = lineErrors == null ? Collections.emptyList() : List.copyOf(lineErrors);
		this.evidence = evidence;
	}

	public static InventoryException badRequest(String code, String message) {
		return new InventoryException(HttpStatus.BAD_REQUEST, code, RejectionClass.DEFINITIVE_BUSINESS_REJECTION, message, null, null, null);
	}

	public static InventoryException badRequest(String code, String message, Map<String, String> fieldErrors) {
		return new InventoryException(HttpStatus.BAD_REQUEST, code, RejectionClass.DEFINITIVE_BUSINESS_REJECTION, message, fieldErrors, null, null);
	}

	public static InventoryException unprocessableLines(String code, String message, List<LineError> lineErrors) {
		return new InventoryException(HttpStatus.UNPROCESSABLE_CONTENT, code, RejectionClass.DEFINITIVE_BUSINESS_REJECTION, message, null, lineErrors, null);
	}

	public static InventoryException conflictLines(String code, String message, List<LineError> lineErrors) {
		return new InventoryException(HttpStatus.CONFLICT, code, RejectionClass.DEFINITIVE_BUSINESS_REJECTION, message, null, lineErrors, null);
	}

	public static InventoryException unauthorized(String code, String message) {
		return new InventoryException(HttpStatus.UNAUTHORIZED, code, RejectionClass.AUTH_OR_PERMISSION, message, null, null, null);
	}

	public static InventoryException forbidden(String code, String message) {
		return new InventoryException(HttpStatus.FORBIDDEN, code, RejectionClass.AUTH_OR_PERMISSION, message, null, null, null);
	}

	public static InventoryException notFound(String code, String message) {
		return new InventoryException(HttpStatus.NOT_FOUND, code, RejectionClass.DEFINITIVE_BUSINESS_REJECTION, message, null, null, null);
	}

	public static InventoryException conflict(String code, String message) {
		return new InventoryException(HttpStatus.CONFLICT, code, RejectionClass.DEFINITIVE_BUSINESS_REJECTION, message, null, null, null);
	}

	public static InventoryException countInProgress(String message) {
		return new InventoryException(
				HttpStatus.CONFLICT,
				"PRODUCT_COUNT_IN_PROGRESS",
				RejectionClass.TRANSIENT_OR_UNCERTAIN,
				message,
				null,
				null,
				null);
	}

	public static InventoryException initialStockAlreadyRecorded(String message, InitialStockEvidence evidence) {
		return new InventoryException(
				HttpStatus.CONFLICT,
				"INITIAL_STOCK_ALREADY_RECORDED",
				RejectionClass.DEFINITIVE_BUSINESS_REJECTION,
				message,
				null,
				null,
				evidence);
	}

	public static InventoryException idempotencyConflict(String message) {
		return new InventoryException(
				HttpStatus.CONFLICT,
				"IDEMPOTENCY_CONFLICT",
				RejectionClass.IDEMPOTENCY_CONFLICT,
				message,
				null,
				null,
				null);
	}

	public static InventoryException inProgress(String message) {
		return new InventoryException(
				HttpStatus.CONFLICT,
				"OPERATION_IN_PROGRESS",
				RejectionClass.IN_PROGRESS,
				message,
				null,
				null,
				null);
	}

	public static InventoryException serviceUnavailable(String code, String message) {
		return new InventoryException(
				HttpStatus.SERVICE_UNAVAILABLE,
				code,
				RejectionClass.TRANSIENT_OR_UNCERTAIN,
				message,
				null,
				null,
				null);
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

	public List<LineError> lineErrors() {
		return lineErrors;
	}

	public InitialStockEvidence evidence() {
		return evidence;
	}

	@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
	public record LineError(
			int lineIndex,
			UUID productId,
			String code,
			String message,
			BigDecimal availableQuantity,
			UUID orderItemId,
			BigDecimal requestedQuantity,
			BigDecimal currentSellingPrice,
			String currentProductStatus) {

		public LineError(
				int lineIndex,
				UUID productId,
				String code,
				String message,
				BigDecimal availableQuantity) {
			this(lineIndex, productId, code, message, availableQuantity, null, null, null, null);
		}
	}

	public record InitialStockEvidence(
			UUID existingVoucherId,
			UUID tenantId,
			UUID productId,
			String operationType,
			boolean isInitialStock) {
	}
}
