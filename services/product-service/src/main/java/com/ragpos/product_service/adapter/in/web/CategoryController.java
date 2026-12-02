package com.ragpos.product_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.product_service.adapter.in.web.dto.ProductRequests.CreateCategory;
import com.ragpos.product_service.adapter.in.web.dto.ProductRequests.UpdateCategory;
import com.ragpos.product_service.application.port.in.CategoryUseCase;
import com.ragpos.product_service.application.query.CategoryView;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/categories")
public class CategoryController {

    private final CategoryUseCase categories;

    public CategoryController(CategoryUseCase categories) {
        this.categories = categories;
    }

    @GetMapping
    @RequirePermission({"product.manage", "sales.order.create", "inventory.read"})
    public List<CategoryView> list(AuthenticatedPrincipal principal) {
        return categories.list(principal.requireTenantId());
    }

    @PostMapping
    @RequirePermission("product.manage")
    public ResponseEntity<CategoryView> create(AuthenticatedPrincipal principal, @Valid @RequestBody CreateCategory body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(categories.create(principal.requireTenantId(), body.categoryName()));
    }

    @PutMapping("/{categoryId}")
    @RequirePermission("product.manage")
    public CategoryView update(AuthenticatedPrincipal principal, @PathVariable UUID categoryId, @RequestBody UpdateCategory body) {
        return categories.update(principal.requireTenantId(), categoryId, body.categoryName(), body.status());
    }
}
