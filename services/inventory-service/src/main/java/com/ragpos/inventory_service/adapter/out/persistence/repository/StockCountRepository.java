package com.ragpos.inventory_service.adapter.out.persistence.repository;

import com.ragpos.inventory_service.adapter.out.persistence.entity.StockCountEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StockCountRepository extends JpaRepository<StockCountEntity, UUID>, JpaSpecificationExecutor<StockCountEntity> {

    Optional<StockCountEntity> findByTenantIdAndCountId(UUID tenantId, UUID countId);

    List<StockCountEntity> findByTenantIdAndCountIdIn(UUID tenantId, Collection<UUID> countIds);
}
