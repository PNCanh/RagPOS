package com.ragpos.order_service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Real PostgreSQL with the production sales_db DDL plus the discount_policies migration. The container is a
 * JVM-wide singleton (not {@code @Container}) because the cached Spring context outlives any one test class.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(StubPortsConfig.class)
public abstract class OrderDatabaseTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("pgvector/pgvector:pg16")
            .withDatabaseName("sales_db")
            .withInitScripts("schema/common/operation_requests.sql", "schema/common/outbox_events.sql",
                    "schema/05_sales.sql", "schema/discount_policies.sql");

    static {
        POSTGRES.start();
    }

    @Autowired
    protected StubPortsConfig.InMemoryProductPort products;

    @Autowired
    protected StubPortsConfig.InMemoryCustomerPort customers;

    @Autowired
    protected StubPortsConfig.InMemoryInventoryPort inventory;

    @Autowired
    protected StubPortsConfig.InMemoryPaymentPort payments;
}
