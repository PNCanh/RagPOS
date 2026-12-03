package com.ragpos.inventory_service.adapter.out.persistence.repository;

import com.ragpos.inventory_service.adapter.out.persistence.entity.StockReservationItemEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface StockReservationItemRepository extends JpaRepository<StockReservationItemEntity, UUID> {

    /** Product order is the lock order: every multi-product operation locks balances ascending by product id. */
    List<StockReservationItemEntity> findByTenantIdAndReservationIdOrderByProductIdAsc(UUID tenantId, UUID reservationId);
}
