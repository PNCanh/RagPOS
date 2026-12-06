package com.ragpos.product_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.product_service.adapter.out.persistence.entity.CategoryEntity;
import com.ragpos.product_service.adapter.out.persistence.repository.CategoryRepository;
import com.ragpos.product_service.adapter.out.persistence.repository.ProductRepository;
import com.ragpos.product_service.application.port.in.CategoryUseCase;
import com.ragpos.product_service.application.query.CategoryView;
import com.ragpos.product_service.domain.model.CategoryStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class CategoryService implements CategoryUseCase {

    private final CategoryRepository categories;
    private final ProductRepository products;

    public CategoryService(CategoryRepository categories, ProductRepository products) {
        this.categories = categories;
        this.products = products;
    }

    static CategoryView toView(CategoryEntity c) {
        return new CategoryView(c.getCategoryId(), c.getCategoryName(), c.getStatus(), c.getUpdatedAt());
    }

    @Override
    @Transactional(readOnly = true)
    public List<CategoryView> list(UUID tenantId) {
        return categories.findByTenantIdOrderByCategoryNameAsc(tenantId).stream().map(CategoryService::toView).toList();
    }

    @Override
    @Transactional
    public CategoryView create(UUID tenantId, String categoryName) {
        String name = requireName(categoryName);
        if (categories.existsByTenantIdAndCategoryNameIgnoreCase(tenantId, name)) {
            throw DomainException.conflict("CATEGORY_EXISTS", "Danh mục đã tồn tại.");
        }
        CategoryEntity entity = new CategoryEntity();
        entity.setTenantId(tenantId);
        entity.setCategoryName(name);
        return toView(categories.saveAndFlush(entity));
    }

    @Override
    @Transactional
    public CategoryView update(UUID tenantId, UUID categoryId, String categoryName, CategoryStatus status) {
        CategoryEntity entity = categories.findByTenantIdAndCategoryId(tenantId, categoryId)
                .orElseThrow(() -> DomainException.notFound("CATEGORY_NOT_FOUND", "Không tìm thấy danh mục."));
        if (categoryName != null) {
            String name = requireName(categoryName);
            if (!name.equalsIgnoreCase(entity.getCategoryName())
                    && categories.existsByTenantIdAndCategoryNameIgnoreCase(tenantId, name)) {
                throw DomainException.conflict("CATEGORY_EXISTS", "Danh mục đã tồn tại.");
            }
            entity.setCategoryName(name);
        }
        if (status != null) {
            entity.setStatus(status);
        }
        return toView(categories.saveAndFlush(entity));
    }

    private static String requireName(String raw) {
        String name = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
        if (name.isEmpty()) {
            throw DomainException.badRequest("CATEGORY_NAME_REQUIRED", "Vui lòng nhập tên danh mục.");
        }
        if (name.length() > 150) {
            throw DomainException.badRequest("CATEGORY_NAME_TOO_LONG", "Tên danh mục tối đa 150 ký tự.");
        }
        return name;
    }
}
