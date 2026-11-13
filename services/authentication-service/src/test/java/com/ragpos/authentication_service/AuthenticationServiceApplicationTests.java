package com.ragpos.authentication_service;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
		"management.endpoint.health.group.readiness.include=readinessState",
		"spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration"
})
class AuthenticationServiceApplicationTests {

	@Test
	void contextLoads() {
	}

}
