package com.ragpos.inventory_service.adapter.out.persistence.repository;

import com.ragpos.inventory_service.adapter.out.persistence.entity.StockReservationEntity;
import com.ragpos.inventory_service.domain.model.ReservationStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StockReservationRepository extends JpaRepository<StockReservationEntity, UUID> {

    Optional<StockReservationEntity> findByTenantIdAndReservationId(UUID tenantId, UUID reservationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from StockReservationEntity r where r.tenantId = :tenantId and r.reservationId = :reservationId")
    Optional<StockReservationEntity> lockByTenantIdAndReservationId(@Param("tenantId") UUID tenantId,
                                                                    @Param("reservationId") UUID reservationId);

    Optional<StockReservationEntity> findByTenantIdAndOrderIdAndStatus(UUID tenantId, UUID orderId, ReservationStatus status);

    /** Overdue ACTIVE holds not yet flagged for manual reconciliation, oldest first. */
    List<StockReservationEntity> findTop50ByStatusAndRequiresReconciliationFalseAndExpiresAtBeforeOrderByExpiresAtAsc(
            ReservationStatus status, Instant before);
}
