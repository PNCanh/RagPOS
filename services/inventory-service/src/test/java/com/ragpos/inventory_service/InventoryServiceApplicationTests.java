package com.ragpos.inventory_service;

import org.junit.jupiter.api.Test;

/** Boots the full context (JPA validate against the real schema) once; shares the Testcontainers database. */
class InventoryServiceApplicationTests extends InventoryDatabaseTest {

	@Test
	void contextLoads() {
	}

}
