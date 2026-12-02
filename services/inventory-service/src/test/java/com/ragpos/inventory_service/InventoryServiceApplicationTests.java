package com.ragpos.inventory_service;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
		"management.endpoint.health.group.readiness.include=readinessState",
		"spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
		"ragpos.security.jwt-secret=test-only-jwt-secret-key-at-least-32-bytes-long",
		"ragpos.security.internal-secret=test-internal-secret"
})
class InventoryServiceApplicationTests {

	@Test
	void contextLoads() {
	}

}
