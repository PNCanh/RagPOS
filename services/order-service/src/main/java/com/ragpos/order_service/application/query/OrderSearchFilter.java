package com.ragpos.order_service.application.query;

import com.ragpos.order_service.domain.model.OrderStatus;

import java.time.LocalDate;
import java.util.UUID;

/** FR-POS09 search criteria; dates are calendar days in the tenant's zone (Asia/Ho_Chi_Minh), both inclusive. */
public record OrderSearchFilter(LocalDate from, LocalDate to, OrderStatus status, UUID createdBy, String q, UUID productId,
                                int page, int size) {
}
