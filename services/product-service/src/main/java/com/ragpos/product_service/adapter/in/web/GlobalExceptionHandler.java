package com.ragpos.product_service.adapter.in.web;

import com.ragpos.product_service.domain.model.ProductException;
import com.ragpos.product_service.domain.model.RejectionClass;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice
public class GlobalExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	@ExceptionHandler(ProductException.class)
	public ResponseEntity<ApiErrorResponse> handleProductException(ProductException ex) {
		return buildResponse(ex.status(), ex.code(), ex.rejectionClass(), ex.getMessage(), ex.fieldErrors());
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
		Map<String, String> errors = new LinkedHashMap<>();
		for (FieldError error : ex.getBindingResult().getFieldErrors()) {
			errors.putIfAbsent(error.getField(), error.getDefaultMessage());
		}
		return buildResponse(
				HttpStatus.BAD_REQUEST,
				"VALIDATION_ERROR",
				RejectionClass.DEFINITIVE_BUSINESS_REJECTION,
				"Dữ liệu đầu vào không hợp lệ.",
				errors);
	}

	@ExceptionHandler({
			HttpMessageNotReadableException.class,
			MethodArgumentTypeMismatchException.class,
			MissingRequestHeaderException.class
	})
	public ResponseEntity<ApiErrorResponse> handleMalformedRequest(Exception ex) {
		return buildResponse(
				HttpStatus.BAD_REQUEST,
				"INVALID_REQUEST",
				RejectionClass.DEFINITIVE_BUSINESS_REJECTION,
				"Yêu cầu không hợp lệ hoặc thiếu tham số bắt buộc.",
				Collections.emptyMap());
	}

	@ExceptionHandler(ResponseStatusException.class)
	public ResponseEntity<ApiErrorResponse> handleResponseStatus(ResponseStatusException ex) {
		HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
		if (status == null) {
			status = HttpStatus.INTERNAL_SERVER_ERROR;
		}
		RejectionClass rejectionClass = classifyStatus(status);
		String code = switch (status) {
			case UNAUTHORIZED -> "UNAUTHORIZED";
			case FORBIDDEN -> "FORBIDDEN";
			case NOT_FOUND -> "NOT_FOUND";
			case SERVICE_UNAVAILABLE, GATEWAY_TIMEOUT -> "SERVICE_UNAVAILABLE";
			default -> status.name();
		};
		String message = ex.getReason() != null && !ex.getReason().isBlank()
				? ex.getReason()
				: status.getReasonPhrase();
		return buildResponse(status, code, rejectionClass, message, Collections.emptyMap());
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ApiErrorResponse> handleUnexpected(Exception ex) {
		log.error("Unhandled exception in product-service: {}", ex.getClass().getSimpleName());
		return buildResponse(
				HttpStatus.INTERNAL_SERVER_ERROR,
				"INTERNAL_ERROR",
				RejectionClass.TRANSIENT_OR_UNCERTAIN,
				"Lỗi hệ thống tạm thời, vui lòng thử lại sau.",
				Collections.emptyMap());
	}

	private static RejectionClass classifyStatus(HttpStatus status) {
		if (status == HttpStatus.UNAUTHORIZED || status == HttpStatus.FORBIDDEN) {
			return RejectionClass.AUTH_OR_PERMISSION;
		}
		if (status.is5xxServerError() || status == HttpStatus.REQUEST_TIMEOUT || status == HttpStatus.TOO_MANY_REQUESTS) {
			return RejectionClass.TRANSIENT_OR_UNCERTAIN;
		}
		return RejectionClass.DEFINITIVE_BUSINESS_REJECTION;
	}

	private static ResponseEntity<ApiErrorResponse> buildResponse(
			HttpStatus status,
			String code,
			RejectionClass rejectionClass,
			String message,
			Map<String, String> fieldErrors) {
		ApiErrorResponse body = new ApiErrorResponse(
				Instant.now(),
				status.value(),
				code,
				rejectionClass,
				message,
				fieldErrors == null ? Collections.emptyMap() : fieldErrors);
		return ResponseEntity.status(status).body(body);
	}
}
