package com.ragpos.payment_service.adapter.out.persistence.repository;

import com.ragpos.payment_service.adapter.out.persistence.entity.RefundItemEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface RefundItemRepository extends JpaRepository<RefundItemEntity, UUID> {

    List<RefundItemEntity> findByTenantIdAndRefundIdOrderByCreatedAtAsc(UUID tenantId, UUID refundId);
}
