package com.ragpos.common.web;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Always-on advice that maps {@link DomainException} to {@link ApiErrorResponse}. It handles nothing else, so its
 * high precedence never hides a service's own handlers for other exception types.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
public class DomainExceptionHandler {

    @ExceptionHandler(DomainException.class)
    public ResponseEntity<ApiErrorResponse> handleDomain(DomainException ex) {
        return ResponseEntity.status(ex.getStatus()).body(ApiErrorResponse.of(ex));
    }
}
