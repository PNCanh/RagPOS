package com.ragpos.product_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.product_service.adapter.in.web.dto.ProductRequests.CreateProduct;
import com.ragpos.product_service.adapter.in.web.dto.ProductRequests.UpdateProduct;
import com.ragpos.product_service.application.port.in.ProductUseCase;
import com.ragpos.product_service.application.port.in.ProductUseCase.CreateProductCommand;
import com.ragpos.product_service.application.port.in.ProductUseCase.UpdateProductCommand;
import com.ragpos.product_service.application.query.PageResult;
import com.ragpos.product_service.application.query.ProductView;
import com.ragpos.product_service.domain.model.ProductStatus;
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

import java.util.List;
import java.util.UUID;

/** FR-POS02 product lookup for POS/Inventory users and product.manage CRUD for owners/managers. */
@RestController
@RequestMapping("/api/products")
public class ProductController {

    private final ProductUseCase products;

    public ProductController(ProductUseCase products) {
        this.products = products;
    }

    @GetMapping
    @RequirePermission({"product.manage", "sales.order.create", "inventory.read"})
    public PageResult<ProductView> search(
            AuthenticatedPrincipal principal,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) ProductStatus status,
            @RequestParam(required = false) List<UUID> ids,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return products.search(principal.requireTenantId(), q, categoryId, status, ids, page, size);
    }

    @GetMapping("/{productId}")
    @RequirePermission({"product.manage", "sales.order.create", "inventory.read"})
    public ProductView get(AuthenticatedPrincipal principal, @PathVariable UUID productId) {
        return products.get(principal.requireTenantId(), productId);
    }

    @PostMapping
    @RequirePermission("product.manage")
    public ResponseEntity<ProductView> create(AuthenticatedPrincipal principal, @Valid @RequestBody CreateProduct body) {
        ProductView view = products.create(principal.requireTenantId(), principal.userId(), new CreateProductCommand(
                body.sku(), body.barcode(), body.productName(), body.categoryId(), body.unitCode(),
                body.quantityScale(), body.sellingPrice(), body.currency()));
        return ResponseEntity.status(HttpStatus.CREATED).body(view);
    }

    @PutMapping("/{productId}")
    @RequirePermission("product.manage")
    public ProductView update(AuthenticatedPrincipal principal, @PathVariable UUID productId, @RequestBody UpdateProduct body) {
        return products.update(principal.requireTenantId(), principal.userId(), productId, new UpdateProductCommand(
                body.barcode(), body.productName(), body.categoryId(), body.sellingPrice(), body.status()));
    }
}
