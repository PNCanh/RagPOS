package com.ragpos.product_service.application.port.in;

import com.ragpos.product_service.application.query.CategoryView;
import com.ragpos.product_service.domain.model.CategoryStatus;

import java.util.List;
import java.util.UUID;

public interface CategoryUseCase {

    List<CategoryView> list(UUID tenantId);

    CategoryView create(UUID tenantId, String categoryName);

    CategoryView update(UUID tenantId, UUID categoryId, String categoryName, CategoryStatus status);
}
