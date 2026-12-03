package com.ragpos.order_service.application.port.in;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.order_service.application.query.CompletedOrderView;
import com.ragpos.order_service.application.query.OrderDetailView;
import com.ragpos.order_service.application.query.OrderSearchFilter;
import com.ragpos.order_service.application.query.OrderView;
import com.ragpos.order_service.application.query.PageResult;

import java.time.Instant;
import java.util.UUID;

/** FR-POS09 (look up orders) and FR-POS10 (cancel an order that has not been paid). */
public interface OrderHistoryUseCase {

    /** read.own sees only the caller's orders; read.all may filter by any cashier. */
    PageResult<OrderView> search(AuthenticatedPrincipal actor, OrderSearchFilter filter);

    OrderDetailView detail(AuthenticatedPrincipal actor, UUID orderId);

    /** DRAFT or AWAITING_PAYMENT with nothing collected; a pending QR is expired and the stock hold released first. */
    OrderView cancel(AuthenticatedPrincipal actor, UUID orderId, String reason);

    /** Report's reconciliation feed: completed sales in completion order; {@code tenantId} null means every tenant. */
    PageResult<CompletedOrderView> completedSince(UUID tenantId, Instant since, int page, int size);
}
