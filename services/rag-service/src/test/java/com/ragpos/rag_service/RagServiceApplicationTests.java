package com.ragpos.rag_service;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {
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
