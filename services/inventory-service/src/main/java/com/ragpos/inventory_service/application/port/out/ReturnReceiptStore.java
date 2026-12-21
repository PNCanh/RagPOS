package com.ragpos.inventory_service.application.port.out;

import java.math.BigDecimal;
import com.ragpos.inventory_service.domain.model.DamageReasonCode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.ragpos.inventory_service.domain.model.ReturnDiscrepancyType;

public interface ReturnReceiptStore {
    record Report(UUID receiptItemId, ReturnDiscrepancyType type, String description) {}
    record Incident(UUID incidentId, UUID receiptId, UUID receiptItemId, UUID productId,
                    String type, String description, UUID linkedCountId) {}
    Incident report(UUID tenant, UUID actor, String key, UUID receipt, Report input);
    List<Incident> incidents(UUID tenant, UUID receipt);
    ReturnSalesPort.ReturnSnapshot source(UUID tenant, UUID id);


	record LineInput(UUID returnItemId, BigDecimal sellableQuantity, BigDecimal damagedQuantity, String conditionNote, DamageReasonCode damageReasonCode, String damageReasonDetail) {
	}

	record CreateCommand(UUID tenantId, UUID actorUserId, String requestKey, UUID returnId, String note,
						 List<LineInput> lines, boolean async) {
	}

	record ReceiptItemView(UUID receiptItemId, UUID returnItemId, UUID orderItemId, UUID productId,
						   UUID saleTransactionId, BigDecimal receivedQuantity, BigDecimal sellableQuantity,
						   BigDecimal damagedQuantity, String conditionNote, DamageReasonCode damageReasonCode, String damageReasonDetail) {
	}

	record ReceiptView(UUID receiptId, UUID returnId, UUID orderId, String status, UUID receivedBy, Instant receivedAt,
					   String note, UUID stockOperationId, Instant createdAt, List<ReceiptItemView> items) {
	}

	/** Creates a CONFIRMED receipt (idempotent per request key); replays return the stored receipt. */
	ReceiptView create(CreateCommand command);

	Optional<ReceiptView> find(UUID tenantId, UUID receiptId);

	List<ReceiptView> list(UUID tenantId, UUID returnId, int limit);
}
