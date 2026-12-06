package com.ragpos.order_service.adapter.out.persistence.repository;

import com.ragpos.order_service.adapter.out.persistence.entity.ReturnItemEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ReturnItemRepository extends JpaRepository<ReturnItemEntity, UUID> {

    List<ReturnItemEntity> findByTenantIdAndReturnIdOrderByCreatedAtAsc(UUID tenantId, UUID returnId);

    /** Every return line ever filed against an order, across all its return requests. */
    List<ReturnItemEntity> findByTenantIdAndOrderId(UUID tenantId, UUID orderId);
}
