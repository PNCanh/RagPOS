package com.ragpos.order_service.adapter.out.persistence.repository;

import com.ragpos.order_service.adapter.out.persistence.entity.OrderHistoryEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderHistoryRepository extends JpaRepository<OrderHistoryEntity, UUID> {

    List<OrderHistoryEntity> findByTenantIdAndOrderIdOrderByOccurredAtAsc(UUID tenantId, UUID orderId);

    Optional<OrderHistoryEntity> findFirstByTenantIdAndOrderIdAndActionOrderByOccurredAtDesc(UUID tenantId, UUID orderId, String action);
}
