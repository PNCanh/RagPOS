package com.ragpos.report_service;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Base class: real PostgreSQL initialised with the production reporting_db DDL copied from infra/postgres/sql at
 * build time. Singleton container, started once per JVM (see the inventory-service counterpart for why).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(StubPortsConfig.class)
public abstract class ReportDatabaseTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("pgvector/pgvector:pg16")
            .withDatabaseName("reporting_db")
            .withInitScripts("schema/common/inbox_events.sql", "schema/07_report.sql");

    static {
        POSTGRES.start();
    }
}
