package com.ragpos.inventory_service;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
		"spring.profiles.active=test",
		"inventory.count.expiry-scheduler-enabled=false",
		"inventory.reservation.expiry-scheduler-enabled=false"
})
class InventoryServiceApplicationTests {

	@Test
	void contextLoads() {
	}

}
