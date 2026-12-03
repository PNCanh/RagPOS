package com.ragpos.order_service.adapter.out.persistence.repository;

import com.ragpos.order_service.adapter.out.persistence.entity.ReturnRequestEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReturnRequestRepository extends JpaRepository<ReturnRequestEntity, UUID>, JpaSpecificationExecutor<ReturnRequestEntity> {

    Optional<ReturnRequestEntity> findByTenantIdAndReturnId(UUID tenantId, UUID returnId);

    /** Taken after the order's own row lock, so approve, refund-result and stock-received serialise per return. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from ReturnRequestEntity r where r.tenantId = :tenantId and r.returnId = :returnId")
    Optional<ReturnRequestEntity> lockByTenantIdAndReturnId(@Param("tenantId") UUID tenantId, @Param("returnId") UUID returnId);

    List<ReturnRequestEntity> findByTenantIdAndOrderIdOrderByCreatedAtAsc(UUID tenantId, UUID orderId);
}
