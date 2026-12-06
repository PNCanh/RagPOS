package com.ragpos.order_service.application.port.in;

import com.ragpos.order_service.application.query.DiscountPolicyView;

import java.math.BigDecimal;
import java.util.UUID;

/** FR-POS04 policy side: what the owner allows cashiers to discount. */
public interface DiscountPolicyUseCase {

    DiscountPolicyView get(UUID tenantId);

    DiscountPolicyView set(UUID tenantId, UUID actorUserId, BigDecimal maxPercent, BigDecimal maxAmount);
}
