package com.ragpos.payment_service;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Real PostgreSQL with the production payment_db DDL; the mock VietQR provider is the real bean under test.
 * The container is a JVM-wide singleton (not a JUnit-managed {@code @Container}) so the cached Spring context
 * keeps a valid JDBC URL across test classes; Ryuk or JVM exit cleans it up.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(StubSalesConfig.class)
public abstract class PaymentDatabaseTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("pgvector/pgvector:pg16")
            .withDatabaseName("payment_db")
            .withInitScripts("schema/common/operation_requests.sql", "schema/common/outbox_events.sql", "schema/06_payment.sql");

    static {
        POSTGRES.start();
    }
}
