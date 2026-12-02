package com.ragpos.order_service.adapter.out.persistence.repository;

import com.ragpos.order_service.adapter.out.persistence.entity.OrderItemEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderItemRepository extends JpaRepository<OrderItemEntity, UUID> {

    List<OrderItemEntity> findByTenantIdAndOrderIdOrderByCreatedAtAsc(UUID tenantId, UUID orderId);

    Optional<OrderItemEntity> findByTenantIdAndOrderIdAndOrderItemId(UUID tenantId, UUID orderId, UUID orderItemId);

    Optional<OrderItemEntity> findByTenantIdAndOrderIdAndProductId(UUID tenantId, UUID orderId, UUID productId);
}
