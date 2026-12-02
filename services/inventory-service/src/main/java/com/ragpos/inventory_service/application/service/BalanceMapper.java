package com.ragpos.inventory_service.application.service;

import com.ragpos.inventory_service.adapter.out.persistence.entity.InventoryBalanceEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.ReservationHistoryEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.StockTransactionEntity;
import com.ragpos.inventory_service.application.query.BalanceView;
import com.ragpos.inventory_service.application.query.ReservationHistoryView;
import com.ragpos.inventory_service.application.query.StockTransactionView;

import java.math.BigDecimal;

final class BalanceMapper {

    private BalanceMapper() {
    }

    /** SRS FR-INV01: low stock when A is below a positive threshold; threshold 0 or unset never warns. */
    static boolean isLowStock(BigDecimal available, BigDecimal minimum) {
        return minimum != null && minimum.signum() > 0 && available.compareTo(minimum) < 0;
    }

    static BalanceView toView(InventoryBalanceEntity b) {
        BigDecimal available = b.getAvailableQuantity();
        return new BalanceView(
                b.getProductId(),
                b.getUnitCode(),
                b.getQuantityScale(),
                b.getOnHandQuantity(),
                b.getReservedQuantity(),
                available,
                b.getMinimumQuantity(),
                isLowStock(available, b.getMinimumQuantity()),
                b.getVersion(),
                b.getUpdatedAt()
        );
    }

    static StockTransactionView toView(StockTransactionEntity t) {
        return new StockTransactionView(
                t.getTransactionId(), t.getProductId(), t.getMovementType(), t.getQuantityDelta(),
                t.getOnHandBefore(), t.getOnHandAfter(), t.getReservedBefore(), t.getReservedAfter(),
                t.getOrderId(), t.getOrderItemId(), t.getReservationId(), t.getAdjustmentId(), t.getReceiptItemId(),
                t.getOperationId(), t.getActorUserId(), t.getSourceService(), t.getReason(), t.getOccurredAt()
        );
    }

    static ReservationHistoryView toView(ReservationHistoryEntity h) {
        return new ReservationHistoryView(
                h.getHistoryId(), h.getReservationId(), h.getProductId(), h.getAction(), h.getQuantityDelta(),
                h.getReservedBefore(), h.getReservedAfter(), h.getActorUserId(), h.getSourceService(), h.getReason(),
                h.getOccurredAt()
        );
    }
}
