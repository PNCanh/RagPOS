package com.ragpos.inventory_service.adapter.out.persistence.repository;

import com.ragpos.inventory_service.adapter.out.persistence.entity.StockTransactionEntity;
import com.ragpos.inventory_service.domain.model.MovementType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.Optional;
import java.util.UUID;

public interface StockTransactionRepository
        extends JpaRepository<StockTransactionEntity, UUID>, JpaSpecificationExecutor<StockTransactionEntity> {

    /** The SALE_OUT row of a sold line (unique per tenant and order item); a return receipt reverses it. */
    Optional<StockTransactionEntity> findByTenantIdAndOrderItemIdAndMovementType(UUID tenantId, UUID orderItemId, MovementType movementType);

    /** The ADJUSTMENT row of an approved adjustment request (unique per tenant and adjustment). */
    Optional<StockTransactionEntity> findByTenantIdAndAdjustmentId(UUID tenantId, UUID adjustmentId);

    /** The RETURN_IN row written for a receipt line, if its sellable part was stocked. */
    Optional<StockTransactionEntity> findByTenantIdAndReceiptItemId(UUID tenantId, UUID receiptItemId);
}
