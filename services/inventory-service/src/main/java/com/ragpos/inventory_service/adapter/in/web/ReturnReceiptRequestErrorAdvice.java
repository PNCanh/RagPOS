package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.domain.model.RejectionClass;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Normalizes DomainException and malformed-request errors of {@link ReturnReceiptController} so responses carry both
 * ragpos-common fields ({@code status}, {@code errorCode}) and inventory recovery fields ({@code code},
 * {@code rejectionClass}). Runs ahead of {@link com.ragpos.common.web.DomainExceptionHandler} (+100) for this
 * controller only.
 */
@RestControllerAdvice(assignableTypes = ReturnReceiptController.class)
@Order(Ordered.HIGHEST_PRECEDENCE + 50)
public class ReturnReceiptRequestErrorAdvice {

	private static final Set<String> DEFINITIVE_BUSINESS_CODES = Set.of(
			"COUNT_LOCKED",
			"RECEIVED_EXCEEDS_APPROVED",
			"INVALID_DAMAGE_REASON",
			"INVALID_QUANTITY",
			"RETURN_NOT_RECEIVABLE",
			"RETURN_NOT_FOUND",
			"RETURN_ITEM_NOT_FOUND",
			"RETURN_ITEM_DUPLICATED",
			"SALE_TRANSACTION_NOT_FOUND",
			"SALE_TRANSACTION_MISMATCH",
			"BALANCE_NOT_FOUND",
			"INVALID_OR_DUPLICATE_INCIDENT",
			"INVALID_REPORT",
			"INVALID_REQUEST",
			"INVALID_PAGE",
			"RECEIPT_NOT_FOUND",
			"INCIDENT_NOT_FOUND",
			"MISSING_IDEMPOTENCY_KEY",
			"INVALID_IDEMPOTENCY_KEY",
			"VALIDATION_ERROR",
			"RECEIPT_LINES_REQUIRED",
			"QUANTITY_OUT_OF_RANGE"
	);

	private static final Set<String> TRANSIENT_CODES = Set.of(
			"ORDER_SERVICE_UNAVAILABLE",
			"ORDER_SERVICE_ERROR",
			"ORDER_BAD_RESPONSE"
	);

	public record ReturnReceiptErrorResponse(
			int status,
			String errorCode,
			String code,
			RejectionClass rejectionClass,
			String message,
			Map<String, String> fieldErrors,
			Instant timestamp
	) {
		static ReturnReceiptErrorResponse of(int status, String code, RejectionClass rejectionClass, String message,
				Map<String, String> fieldErrors) {
			return new ReturnReceiptErrorResponse(
					status,
					code,
					code,
					rejectionClass,
					message,
					fieldErrors == null ? Map.of() : fieldErrors,
					Instant.now());
		}
	}

	@ExceptionHandler(DomainException.class)
	public ResponseEntity<ReturnReceiptErrorResponse> handleDomain(DomainException ex) {
		int status = ex.getStatus().value();
		String code = ex.getErrorCode();
		RejectionClass rejectionClass = classify(status, code);
		return ResponseEntity.status(ex.getStatus())
				.body(ReturnReceiptErrorResponse.of(status, code, rejectionClass, ex.getMessage(), ex.getFieldErrors()));
	}

	@ExceptionHandler({
			HttpMessageNotReadableException.class,
			MethodArgumentTypeMismatchException.class,
			MissingRequestHeaderException.class,
			MissingServletRequestParameterException.class
	})
	public ResponseEntity<ReturnReceiptErrorResponse> handleMalformed(Exception ex) {
		return ResponseEntity.badRequest().body(ReturnReceiptErrorResponse.of(
				400,
				"INVALID_REQUEST",
				RejectionClass.DEFINITIVE_BUSINESS_REJECTION,
				"Yêu cầu không hợp lệ hoặc sai định dạng.",
				Map.of()));
	}

	private static RejectionClass classify(int status, String code) {
		if ("IDEMPOTENCY_KEY_REUSED".equals(code) || "IDEMPOTENCY_CONFLICT".equals(code)) {
			return RejectionClass.IDEMPOTENCY_CONFLICT;
		}
		if ("OPERATION_IN_PROGRESS".equals(code)) {
			return RejectionClass.IN_PROGRESS;
		}
		if (status == 401 || status == 403) {
			return RejectionClass.AUTH_OR_PERMISSION;
		}
		if (status >= 500 || TRANSIENT_CODES.contains(code)) {
			return RejectionClass.TRANSIENT_OR_UNCERTAIN;
		}
		if ((status == 400 || status == 404 || status == 409 || status == 422) && DEFINITIVE_BUSINESS_CODES.contains(code)) {
			return RejectionClass.DEFINITIVE_BUSINESS_REJECTION;
		}
		return RejectionClass.TRANSIENT_OR_UNCERTAIN;
	}
}
