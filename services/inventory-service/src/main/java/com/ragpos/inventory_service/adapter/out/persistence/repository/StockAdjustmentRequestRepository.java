package com.ragpos.inventory_service.adapter.out.persistence.repository;

import com.ragpos.inventory_service.adapter.out.persistence.entity.StockAdjustmentRequestEntity;
import com.ragpos.inventory_service.domain.model.AdjustmentStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StockAdjustmentRequestRepository
        extends JpaRepository<StockAdjustmentRequestEntity, UUID>, JpaSpecificationExecutor<StockAdjustmentRequestEntity> {

    Optional<StockAdjustmentRequestEntity> findByTenantIdAndAdjustmentId(UUID tenantId, UUID adjustmentId);

    /** Decisions serialise per request, so approving twice cannot apply the delta twice. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from StockAdjustmentRequestEntity a where a.tenantId = :tenantId and a.adjustmentId = :adjustmentId")
    Optional<StockAdjustmentRequestEntity> lockByTenantIdAndAdjustmentId(@Param("tenantId") UUID tenantId,
                                                                        @Param("adjustmentId") UUID adjustmentId);

    /** At most one PENDING request per product (partial unique index). */
    Optional<StockAdjustmentRequestEntity> findByTenantIdAndProductIdAndStatus(UUID tenantId, UUID productId, AdjustmentStatus status);

    boolean existsByTenantIdAndCountId(UUID tenantId, UUID countId);

    List<StockAdjustmentRequestEntity> findByTenantIdAndCountIdIn(UUID tenantId, Collection<UUID> countIds);
}
