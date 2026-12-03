package com.ragpos.inventory_service;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Base class: real PostgreSQL (pgvector image, same as compose) initialised with the production
 * inventory_db DDL copied from infra/postgres/sql at build time. Hibernate runs with ddl-auto=validate.
 * <p>
 * Singleton container (started once per JVM, reclaimed by Ryuk): with {@code @Testcontainers/@Container}
 * the container stops after the first test class while the cached Spring context still points at its port.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(StubSalesConfig.class)
public abstract class InventoryDatabaseTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("pgvector/pgvector:pg16")
            .withDatabaseName("inventory_db")
            .withInitScripts("schema/common/operation_requests.sql", "schema/common/outbox_events.sql", "schema/04_inventory.sql");

    static {
        POSTGRES.start();
    }
}
