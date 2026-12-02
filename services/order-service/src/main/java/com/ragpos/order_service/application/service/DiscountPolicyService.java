package com.ragpos.order_service.application.service;

import com.ragpos.common.money.MoneyMath;
import com.ragpos.common.web.DomainException;
import com.ragpos.order_service.adapter.out.persistence.entity.DiscountPolicyEntity;
import com.ragpos.order_service.adapter.out.persistence.repository.DiscountPolicyRepository;
import com.ragpos.order_service.application.port.in.DiscountPolicyUseCase;
import com.ragpos.order_service.application.query.DiscountPolicyView;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

@Service
public class DiscountPolicyService implements DiscountPolicyUseCase {

    private final DiscountPolicyRepository policies;

    public DiscountPolicyService(DiscountPolicyRepository policies) {
        this.policies = policies;
    }

    @Override
    @Transactional(readOnly = true)
    public DiscountPolicyView get(UUID tenantId) {
        return policies.findById(tenantId)
                .map(p -> new DiscountPolicyView(true, p.getMaxPercent(), p.getMaxAmount(), p.getUpdatedAt()))
                .orElse(new DiscountPolicyView(false, new BigDecimal("0.00"), null, null));
    }

    @Override
    @Transactional
    public DiscountPolicyView set(UUID tenantId, UUID actorUserId, BigDecimal maxPercent, BigDecimal maxAmount) {
        if (maxPercent == null || maxPercent.signum() < 0 || maxPercent.compareTo(new BigDecimal("100")) > 0) {
            throw DomainException.badRequest("INVALID_POLICY", "Tỷ lệ giảm tối đa phải từ 0 đến 100.");
        }
        if (maxAmount != null && maxAmount.signum() < 0) {
            throw DomainException.badRequest("INVALID_POLICY", "Số tiền giảm tối đa không được âm.");
        }
        DiscountPolicyEntity entity = policies.findById(tenantId).orElseGet(() -> {
            DiscountPolicyEntity created = new DiscountPolicyEntity();
            created.setTenantId(tenantId);
            return created;
        });
        entity.setMaxPercent(maxPercent.setScale(2, RoundingMode.HALF_UP));
        entity.setMaxAmount(maxAmount == null ? null : MoneyMath.money(maxAmount));
        entity.setUpdatedBy(actorUserId);
        DiscountPolicyEntity saved = policies.saveAndFlush(entity);
        return new DiscountPolicyView(true, saved.getMaxPercent(), saved.getMaxAmount(), saved.getUpdatedAt());
    }
}
