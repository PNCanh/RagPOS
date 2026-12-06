package com.ragpos.customer_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.customer_service.application.port.in.CustomerUseCase;
import com.ragpos.customer_service.application.query.CustomerView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Lookup for Sales when a customer is attached to an order (X-Internal-Token + X-Tenant-Id); 404 for other tenants. */
@RestController
@RequestMapping("/internal/customers")
public class InternalCustomerController {

    private final CustomerUseCase customers;

    public InternalCustomerController(CustomerUseCase customers) {
        this.customers = customers;
    }

    @GetMapping("/{customerId}")
    public CustomerView get(AuthenticatedPrincipal principal, @PathVariable UUID customerId) {
        return customers.get(principal.requireTenantId(), customerId);
    }
}
