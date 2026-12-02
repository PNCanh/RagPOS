package com.ragpos.inventory_service;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Base class: real PostgreSQL (pgvector image, same as compose) initialised with the production
 * inventory_db DDL copied from infra/postgres/sql at build time. Hibernate runs with ddl-auto=validate.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
public abstract class InventoryDatabaseTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("pgvector/pgvector:pg16")
            .withDatabaseName("inventory_db")
            .withInitScripts("schema/common/operation_requests.sql", "schema/common/outbox_events.sql", "schema/04_inventory.sql");
}
