package com.ragpos.product_service.adapter.out.persistence.repository;

import com.ragpos.product_service.adapter.out.persistence.entity.CategoryEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CategoryRepository extends JpaRepository<CategoryEntity, UUID> {

    List<CategoryEntity> findByTenantIdOrderByCategoryNameAsc(UUID tenantId);

    Optional<CategoryEntity> findByTenantIdAndCategoryId(UUID tenantId, UUID categoryId);

    boolean existsByTenantIdAndCategoryNameIgnoreCase(UUID tenantId, String categoryName);
}
