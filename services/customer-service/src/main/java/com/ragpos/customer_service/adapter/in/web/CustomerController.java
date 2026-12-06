package com.ragpos.customer_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.customer_service.adapter.in.web.dto.CustomerRequests.CreateCustomer;
import com.ragpos.customer_service.adapter.in.web.dto.CustomerRequests.UpdateCustomer;
import com.ragpos.customer_service.application.port.in.CustomerUseCase;
import com.ragpos.customer_service.application.port.in.CustomerUseCase.CreateCustomerCommand;
import com.ragpos.customer_service.application.port.in.CustomerUseCase.UpdateCustomerCommand;
import com.ragpos.customer_service.application.query.CustomerView;
import com.ragpos.customer_service.application.query.PageResult;
import com.ragpos.customer_service.domain.model.CustomerStatus;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** SRS 2.2.3: customer lookup for cashiers (FR-POS05) and customer.manage CRUD for owners/managers. */
@RestController
@RequestMapping("/api/customers")
public class CustomerController {

    private final CustomerUseCase customers;

    public CustomerController(CustomerUseCase customers) {
        this.customers = customers;
    }

    @GetMapping
    @RequirePermission({"customer.manage", "sales.order.create"})
    public PageResult<CustomerView> search(
            AuthenticatedPrincipal principal,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String phone,
            @RequestParam(required = false) CustomerStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return customers.search(principal.requireTenantId(), q, phone, status, page, size);
    }

    @GetMapping("/{customerId}")
    @RequirePermission({"customer.manage", "sales.order.create"})
    public CustomerView get(AuthenticatedPrincipal principal, @PathVariable UUID customerId) {
        return customers.get(principal.requireTenantId(), customerId);
    }

    @PostMapping
    @RequirePermission("customer.manage")
    public ResponseEntity<CustomerView> create(AuthenticatedPrincipal principal, @Valid @RequestBody CreateCustomer body) {
        CustomerView view = customers.create(principal.requireTenantId(), principal.userId(),
                new CreateCustomerCommand(body.fullName(), body.phone(), body.email(), body.address()));
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @PutMapping("/{customerId}")
    @RequirePermission("customer.manage")
    public CustomerView update(AuthenticatedPrincipal principal, @PathVariable UUID customerId, @RequestBody UpdateCustomer body) {
        return customers.update(principal.requireTenantId(), customerId,
                new UpdateCustomerCommand(body.fullName(), body.phone(), body.email(), body.address(), body.status()));
    }
}
