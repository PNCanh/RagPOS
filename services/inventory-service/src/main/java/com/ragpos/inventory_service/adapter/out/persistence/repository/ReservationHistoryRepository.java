package com.ragpos.inventory_service.adapter.out.persistence.repository;

import com.ragpos.inventory_service.adapter.out.persistence.entity.ReservationHistoryEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.UUID;

public interface ReservationHistoryRepository
        extends JpaRepository<ReservationHistoryEntity, UUID>, JpaSpecificationExecutor<ReservationHistoryEntity> {
}
