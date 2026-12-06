package com.ragpos.order_service.adapter.out.persistence.repository;

import com.ragpos.order_service.adapter.out.persistence.entity.OrderEntity;
import com.ragpos.order_service.domain.model.OrderStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<OrderEntity, UUID>, JpaSpecificationExecutor<OrderEntity> {

    Optional<OrderEntity> findByTenantIdAndOrderId(UUID tenantId, UUID orderId);

    /** Row lock so concurrent line edits on one draft serialise. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OrderEntity o where o.tenantId = :tenantId and o.orderId = :orderId")
    Optional<OrderEntity> lockByTenantIdAndOrderId(@Param("tenantId") UUID tenantId, @Param("orderId") UUID orderId);

    long countByTenantIdAndOrderNumberStartingWith(UUID tenantId, String prefix);

    Page<OrderEntity> findByTenantIdAndCreatedByAndStatus(UUID tenantId, UUID createdBy, OrderStatus status, Pageable pageable);

    Page<OrderEntity> findByTenantIdAndStatus(UUID tenantId, OrderStatus status, Pageable pageable);

    /** Paid orders whose SALE_OUT commit is still outstanding, oldest first (PendingStockScheduler). */
    List<OrderEntity> findTop50ByStatusOrderByPaidAtAsc(OrderStatus status);
}
