package com.ragpos.inventory_service.adapter.out.client;

import com.ragpos.inventory_service.application.port.out.OutboxEventPublisher;
import com.ragpos.inventory_service.application.port.out.OutboxStore.OutboxEventRecord;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Sales accepts cumulative totals and stockOperationId. T14 has no receiver yet, so stays pending. */
@Component
public record ReturnReceiptOutboxPublisher(ReturnSalesPort sales, ObjectMapper mapper) implements OutboxEventPublisher {
    public record Confirmation(UUID actorId, UUID returnId, UUID operationId, List<ReturnSalesPort.ReceivedLine> lines) {}

    @Override public boolean supports(String type) {
        return "RETURN_RECEIPT_CONFIRMED".equals(type);
    }

    @Override public void publish(OutboxEventRecord event) {
        var body = mapper.readValue(event.payloadJson(), Confirmation.class);
        sales.reportStockReceived(event.tenantId(), body.actorId(), body.returnId(), body.lines(), body.operationId());
    }
}
