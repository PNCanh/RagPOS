package com.ragpos.customer_service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "CUSTOMER_TEST_JDBC_URL", matches = ".+")
class CustomerServiceApplicationTests extends CustomerDatabaseTest {

	@Test
	void contextLoads() {
	}

}
