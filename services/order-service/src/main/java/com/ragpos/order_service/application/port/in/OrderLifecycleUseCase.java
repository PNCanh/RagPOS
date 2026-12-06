package com.ragpos.order_service.application.port.in;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.order_service.application.query.OrderView;
import com.ragpos.order_service.application.query.PaymentStateView;

import java.math.BigDecimal;
import java.util.UUID;

/** FR-POS06: confirm a draft (hold stock, await payment) and the reverse step while nothing was collected. */
public interface OrderLifecycleUseCase {

    OrderView confirm(AuthenticatedPrincipal actor, UUID orderId, BigDecimal expectedTotal);

    OrderView reopen(AuthenticatedPrincipal actor, UUID orderId);

    PaymentStateView paymentState(UUID tenantId, UUID actorUserId, UUID orderId);
}
