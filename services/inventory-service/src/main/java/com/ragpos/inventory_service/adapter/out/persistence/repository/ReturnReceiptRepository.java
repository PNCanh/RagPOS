package com.ragpos.inventory_service.adapter.out.persistence.repository;

import com.ragpos.inventory_service.adapter.out.persistence.entity.ReturnReceiptEntity;
import com.ragpos.inventory_service.domain.model.ReceiptStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReturnReceiptRepository extends JpaRepository<ReturnReceiptEntity, UUID> {

    Optional<ReturnReceiptEntity> findByTenantIdAndReceiptId(UUID tenantId, UUID receiptId);

    /** Confirm serialises per receipt. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from ReturnReceiptEntity r where r.tenantId = :tenantId and r.receiptId = :receiptId")
    Optional<ReturnReceiptEntity> lockByTenantIdAndReceiptId(@Param("tenantId") UUID tenantId, @Param("receiptId") UUID receiptId);

    List<ReturnReceiptEntity> findByTenantIdAndReturnIdAndStatus(UUID tenantId, UUID returnId, ReceiptStatus status);

    Page<ReturnReceiptEntity> findByTenantIdOrderByCreatedAtDesc(UUID tenantId, Pageable pageable);

    Page<ReturnReceiptEntity> findByTenantIdAndReturnIdOrderByCreatedAtDesc(UUID tenantId, UUID returnId, Pageable pageable);
}
