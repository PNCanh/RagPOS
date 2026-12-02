package com.ragpos.order_service.application.port.in;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.order_service.application.query.OrderView;
import com.ragpos.order_service.application.query.PageResult;
import com.ragpos.order_service.domain.model.DiscountType;
import com.ragpos.order_service.domain.model.OrderStatus;

import java.math.BigDecimal;
import java.util.UUID;

/** FR-POS01..05: create a draft, pick products, edit lines, apply the basic discount, attach a customer. */
public interface OrderDraftUseCase {

    OrderView createDraft(AuthenticatedPrincipal actor, String idempotencyKey);

    OrderView getOrder(AuthenticatedPrincipal actor, UUID orderId);

    PageResult<OrderView> listOrders(AuthenticatedPrincipal actor, OrderStatus status, int page, int size);

    OrderView addItem(AuthenticatedPrincipal actor, UUID orderId, UUID productId, BigDecimal quantity);

    OrderView updateItemQuantity(AuthenticatedPrincipal actor, UUID orderId, UUID orderItemId, BigDecimal quantity);

    OrderView removeItem(AuthenticatedPrincipal actor, UUID orderId, UUID orderItemId);

    OrderView applyDiscount(AuthenticatedPrincipal actor, UUID orderId, DiscountType type, BigDecimal value);

    OrderView setCustomer(AuthenticatedPrincipal actor, UUID orderId, UUID customerId);
}
