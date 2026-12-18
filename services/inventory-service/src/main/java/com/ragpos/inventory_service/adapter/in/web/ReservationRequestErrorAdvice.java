package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.web.ApiErrorResponse;
import java.util.Map;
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
}
