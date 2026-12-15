package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.inventory_service.domain.model.InventoryException;
import com.ragpos.inventory_service.domain.model.InventoryException.InitialStockEvidence;
import com.ragpos.inventory_service.domain.model.InventoryException.LineError;
import com.ragpos.inventory_service.domain.model.RejectionClass;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice
public class GlobalExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	@ExceptionHandler(InventoryException.class)
	public ResponseEntity<ApiErrorResponse> handleInventoryException(InventoryException ex) {
		return buildResponse(
				ex.status(),
				ex.code(),
				ex.rejectionClass(),
				ex.getMessage(),
				ex.fieldErrors(),
				ex.lineErrors(),
				ex.evidence());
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
				errors,
				Collections.emptyList(),
				null);
	}

	@ExceptionHandler({
			HttpMessageNotReadableException.class,
			MethodArgumentTypeMismatchException.class,
			MissingRequestHeaderException.class,
			MissingServletRequestParameterException.class
	})
	public ResponseEntity<ApiErrorResponse> handleMalformedRequest(Exception ex) {
		return buildResponse(
				HttpStatus.BAD_REQUEST,
				"INVALID_REQUEST",
				RejectionClass.DEFINITIVE_BUSINESS_REJECTION,
				"Yêu cầu không hợp lệ hoặc thiếu tham số bắt buộc.",
				Collections.emptyMap(),
				Collections.emptyList(),
				null);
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
		String message = switch (status) {
			case UNAUTHORIZED -> "Phiên đăng nhập không hợp lệ hoặc đã hết hạn.";
			case FORBIDDEN -> "Bạn không có quyền truy cập tài nguyên này.";
			case NOT_FOUND -> "Không tìm thấy tài nguyên được yêu cầu.";
			case SERVICE_UNAVAILABLE, GATEWAY_TIMEOUT -> "Dịch vụ tạm thời không khả dụng, vui lòng thử lại.";
			default -> status.is4xxClientError() ? "Yêu cầu không hợp lệ." : "Lỗi hệ thống tạm thời, vui lòng thử lại sau.";
		};
		return buildResponse(status, code, rejectionClass, message, Collections.emptyMap(), Collections.emptyList(), null);
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ApiErrorResponse> handleUnexpected(Exception ex) {
		log.error("Unhandled exception in inventory-service: {}", ex.getClass().getSimpleName());
		return buildResponse(
				HttpStatus.INTERNAL_SERVER_ERROR,
				"INTERNAL_ERROR",
				RejectionClass.TRANSIENT_OR_UNCERTAIN,
				"Lỗi hệ thống tạm thời, vui lòng thử lại sau.",
				Collections.emptyMap(),
				Collections.emptyList(),
				null);
	}

	private static RejectionClass classifyStatus(HttpStatus status) {
		if (status == HttpStatus.UNAUTHORIZED || status == HttpStatus.FORBIDDEN) {
			return RejectionClass.AUTH_OR_PERMISSION;
		}
		if (status == HttpStatus.BAD_REQUEST || status == HttpStatus.NOT_FOUND || status == HttpStatus.UNPROCESSABLE_CONTENT) {
			return RejectionClass.DEFINITIVE_BUSINESS_REJECTION;
		}
		return RejectionClass.TRANSIENT_OR_UNCERTAIN;
	}

	private static ResponseEntity<ApiErrorResponse> buildResponse(
			HttpStatus status,
			String code,
			RejectionClass rejectionClass,
			String message,
			Map<String, String> fieldErrors,
			List<LineError> lineErrors,
			InitialStockEvidence evidence) {
		return ResponseEntity.status(status).body(new ApiErrorResponse(
				code,
				rejectionClass,
				message,
				fieldErrors == null ? Collections.emptyMap() : fieldErrors,
				lineErrors == null ? Collections.emptyList() : lineErrors,
				evidence == null ? null : evidence.existingVoucherId(),
				evidence == null ? null : evidence.tenantId(),
				evidence == null ? null : evidence.productId(),
				evidence == null ? null : evidence.operationType(),
				evidence == null ? null : evidence.isInitialStock(),
				Instant.now()));
	}
}
