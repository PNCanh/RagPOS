package com.ragpos.inventory_service;

import static org.mockito.Mockito.*;
import com.ragpos.inventory_service.adapter.out.client.ReturnReceiptOutboxPublisher;
import com.ragpos.inventory_service.application.port.out.OutboxStore.OutboxEventRecord;
import com.ragpos.inventory_service.application.port.out.ReturnSalesPort;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ReturnPublisherTest {
    @Test void retryUsesSameCumulativeOperation() {
        var sales = mock(ReturnSalesPort.class);
        var publisher = new ReturnReceiptOutboxPublisher(sales, new ObjectMapper());
        UUID tenant = UUID.randomUUID(), actor = UUID.randomUUID(), id = UUID.randomUUID(), op = UUID.randomUUID();
        var event = new OutboxEventRecord(UUID.randomUUID(), tenant, "RETURN_RECEIPT_CONFIRMED", 1,
                "RETURN_RECEIPT", UUID.randomUUID(), """
                {"actorId":"%s","returnId":"%s","operationId":"%s","lines":[{"returnItemId":"%s","receivedQuantity":2}]}
                """.formatted(actor,id,op,UUID.randomUUID()), 1, Instant.now());
        publisher.publish(event);
        publisher.publish(event);
        verify(sales,times(2)).reportStockReceived(eq(tenant),eq(actor),eq(id),anyList(),eq(op));
    }
}
