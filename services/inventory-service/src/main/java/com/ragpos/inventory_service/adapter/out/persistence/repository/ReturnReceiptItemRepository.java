package com.ragpos.inventory_service.adapter.out.persistence.repository;

import com.ragpos.inventory_service.adapter.out.persistence.entity.ReturnReceiptItemEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ReturnReceiptItemRepository extends JpaRepository<ReturnReceiptItemEntity, UUID> {

    List<ReturnReceiptItemEntity> findByTenantIdAndReceiptIdOrderByProductIdAsc(UUID tenantId, UUID receiptId);

    List<ReturnReceiptItemEntity> findByTenantIdAndReceiptIdIn(UUID tenantId, Collection<UUID> receiptIds);
}
