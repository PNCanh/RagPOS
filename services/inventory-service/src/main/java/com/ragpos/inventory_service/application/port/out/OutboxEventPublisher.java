package com.ragpos.inventory_service.application.port.out;

import com.ragpos.inventory_service.application.port.out.OutboxStore.OutboxEventRecord;

public interface OutboxEventPublisher {

	boolean supports(String eventType);

	void publish(OutboxEventRecord event);
}
