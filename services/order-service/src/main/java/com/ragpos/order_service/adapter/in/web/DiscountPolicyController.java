package com.ragpos.order_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.order_service.adapter.in.web.dto.OrderRequests.SetPolicy;
import com.ragpos.order_service.application.port.in.DiscountPolicyUseCase;
import com.ragpos.order_service.application.query.DiscountPolicyView;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/discounts/policy")
public class DiscountPolicyController {

    private final DiscountPolicyUseCase policy;

    public DiscountPolicyController(DiscountPolicyUseCase policy) {
        this.policy = policy;
    }

    @GetMapping
    @RequirePermission({"sales.order.create", "sales.discount.manage"})
    public DiscountPolicyView get(AuthenticatedPrincipal principal) {
        return policy.get(principal.requireTenantId());
    }

    @PutMapping
    @RequirePermission("sales.discount.manage")
    public DiscountPolicyView set(AuthenticatedPrincipal principal, @Valid @RequestBody SetPolicy body) {
        return policy.set(principal.requireTenantId(), principal.userId(), body.maxPercent(), body.maxAmount());
    }
}
