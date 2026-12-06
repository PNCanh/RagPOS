package com.ragpos.inventory_service.adapter.out.persistence.repository;

import com.ragpos.inventory_service.adapter.out.persistence.entity.InventoryBalanceEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.InventoryBalanceId;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

public interface InventoryBalanceRepository
        extends JpaRepository<InventoryBalanceEntity, InventoryBalanceId>, JpaSpecificationExecutor<InventoryBalanceEntity> {

    Optional<InventoryBalanceEntity> findByTenantIdAndProductId(UUID tenantId, UUID productId);

    /** SELECT ... FOR UPDATE: every S change serialises on the product's balance row. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from InventoryBalanceEntity b where b.tenantId = :tenantId and b.productId = :productId")
    Optional<InventoryBalanceEntity> lockByTenantIdAndProductId(@Param("tenantId") UUID tenantId, @Param("productId") UUID productId);

    long countByTenantId(UUID tenantId);

    @Query("select coalesce(sum(b.reservedQuantity), 0) from InventoryBalanceEntity b where b.tenantId = :tenantId")
    BigDecimal sumReservedByTenant(@Param("tenantId") UUID tenantId);

    /** Low stock per SRS FR-INV01: a threshold is set, is positive, and A is below it. */
    @Query("""
            select count(b) from InventoryBalanceEntity b
            where b.tenantId = :tenantId and b.minimumQuantity is not null and b.minimumQuantity > 0
              and (b.onHandQuantity - b.reservedQuantity) < b.minimumQuantity
            """)
    long countLowStockByTenant(@Param("tenantId") UUID tenantId);
}
