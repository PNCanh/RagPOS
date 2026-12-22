package com.ragpos.rag_service;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Base class: real pgvector PostgreSQL initialised with the production knowledge_db DDL (baseline + migrations 002-004,
 * copied from infra/postgres at build time). Singleton container, started once per JVM.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({StubEmbeddingConfig.class, StubChatConfig.class, StubBusinessDataConfig.class})
public abstract class LawDatabaseTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("pgvector/pgvector:pg16")
            .withDatabaseName("knowledge_db")
            .withInitScripts("schema/test_extensions.sql", "schema/08_knowledge.sql", "schema/002_legal_graph.ddl.sql",
                    "schema/003_store_documents.ddl.sql", "schema/004_drop_legal_graph.ddl.sql");

    static {
        POSTGRES.start();
    }
}
