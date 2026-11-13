package com.ragpos.rag_service;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
		"spring.datasource.url=jdbc:h2:mem:rag_test;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "management.endpoint.health.group.readiness.include=readinessState,db",
        "management.health.neo4j.enabled=false",
        "spring.neo4j.uri=neo4j://localhost:7687",
		"spring.neo4j.authentication.username=neo4j",
		"spring.neo4j.authentication.password=test-password",
		"spring.autoconfigure.exclude=org.springframework.ai.vectorstore.neo4j.autoconfigure.Neo4jVectorStoreAutoConfiguration"
})
class RagServiceApplicationTests {

	@Test
	void contextLoads() {
	}

}
