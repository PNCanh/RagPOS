package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.web.ApiErrorResponse;
import java.util.Map;
import com.ragpos.inventory_service.domain.model.InventoryException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Keeps malformed-request errors of the reservation endpoints in the ragpos-common {@link ApiErrorResponse} shape
 * (same shape as their DomainException errors). Other controllers keep the inventory GlobalExceptionHandler.
 */
@RestControllerAdvice(assignableTypes = InternalReservationController.class)
@Order(Ordered.HIGHEST_PRECEDENCE + 200)
public class ReservationRequestErrorAdvice {

	@ExceptionHandler({
			HttpMessageNotReadableException.class,
			MethodArgumentTypeMismatchException.class,
			MissingRequestHeaderException.class
	})
	public ResponseEntity<ApiErrorResponse> handleMalformed(Exception ex) {
		return ResponseEntity.badRequest().body(ApiErrorResponse.of(
				400, "INVALID_REQUEST", "Yêu cầu không hợp lệ hoặc sai định dạng.", Map.of()));
	}

	@ExceptionHandler(InventoryException.class)
	public ResponseEntity<?> inventory(InventoryException ex) {
		if ("PRICE_CHANGED_BEFORE_RESERVE".equals(ex.code())) {
			return ResponseEntity.status(ex.status()).body(Map.of("errorCode", ex.code(), "code", ex.code(),
					"message", ex.getMessage(), "lineErrors", ex.lineErrors()));
		}
		String code = switch (ex.code()) {
			case "RESERVATION_ALREADY_COMMITTED" -> "RESERVATION_COMMITTED";
			case "RESERVATION_REJECTED" -> ex.lineErrors().stream().anyMatch(e -> "PRODUCT_COUNT_IN_PROGRESS".equals(e.code()))
					? "COUNT_LOCKED" : "INSUFFICIENT_STOCK";
			default -> ex.code();
		};
		return ResponseEntity.status(ex.status()).body(ApiErrorResponse.of(ex.status().value(), code, ex.getMessage(), ex.fieldErrors()));
	}
}
