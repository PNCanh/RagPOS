package com.ragpos.inventory_service.application.query;

import com.ragpos.inventory_service.adapter.out.persistence.entity.ReturnReceiptEntity;
import com.ragpos.inventory_service.adapter.out.persistence.entity.ReturnReceiptItemEntity;
import com.ragpos.inventory_service.domain.model.ReceiptStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A return receipt and its lines; also the stored idempotent result of its confirmation. */
public record ReturnReceiptView(
        UUID receiptId,
        UUID returnId,
        UUID orderId,
        ReceiptStatus status,
        UUID receivedBy,
        Instant receivedAt,
        String note,
        /** operation_requests id of the RETURN_IN movements; set once CONFIRMED. */
        UUID stockOperationId,
        Instant createdAt,
        List<Item> items
) {
    public record Item(UUID receiptItemId, UUID returnItemId, UUID orderItemId, UUID productId, UUID saleTransactionId,
                       BigDecimal receivedQuantity, BigDecimal sellableQuantity, BigDecimal damagedQuantity, String conditionNote) {
        static Item of(ReturnReceiptItemEntity i) {
            return new Item(i.getReceiptItemId(), i.getReturnItemId(), i.getOrderItemId(), i.getProductId(), i.getSaleTransactionId(),
                    i.getReceivedQuantity(), i.getSellableQuantity(), i.getDamagedQuantity(), i.getConditionNote());
        }
    }

    public static ReturnReceiptView of(ReturnReceiptEntity r, List<ReturnReceiptItemEntity> items, UUID stockOperationId) {
        return new ReturnReceiptView(r.getReceiptId(), r.getReturnId(), r.getOrderId(), r.getStatus(), r.getReceivedBy(),
                r.getReceivedAt(), r.getNote(), stockOperationId, r.getCreatedAt(), items.stream().map(Item::of).toList());
    }
}
