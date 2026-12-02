package com.ragpos.product_service.adapter.out.persistence.repository;

import com.ragpos.product_service.adapter.out.persistence.entity.ProductEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProductRepository extends JpaRepository<ProductEntity, UUID>, JpaSpecificationExecutor<ProductEntity> {

    Optional<ProductEntity> findByTenantIdAndProductId(UUID tenantId, UUID productId);

    List<ProductEntity> findByTenantIdAndProductIdIn(UUID tenantId, Collection<UUID> productIds);

    boolean existsByTenantIdAndSku(UUID tenantId, String sku);

    boolean existsByTenantIdAndBarcode(UUID tenantId, String barcode);

    long countByTenantIdAndCategoryId(UUID tenantId, UUID categoryId);
}
