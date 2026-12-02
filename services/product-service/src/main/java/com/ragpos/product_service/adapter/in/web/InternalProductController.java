package com.ragpos.product_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.product_service.application.port.in.ProductUseCase;
import com.ragpos.product_service.application.query.ProductView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Batch lookup for Sales/Inventory (X-Internal-Token + X-Tenant-Id). */
@RestController
@RequestMapping("/internal/products")
public class InternalProductController {

    private final ProductUseCase products;

    public InternalProductController(ProductUseCase products) {
        this.products = products;
    }

    @GetMapping("/batch")
    public List<ProductView> batch(AuthenticatedPrincipal principal, @RequestParam List<UUID> ids) {
        return products.batch(principal.requireTenantId(), ids);
    }
}
