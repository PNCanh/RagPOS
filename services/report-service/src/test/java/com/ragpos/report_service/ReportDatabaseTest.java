package com.ragpos.report_service;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(StubPortsConfig.class)
abstract class ReportDatabaseTest {

    private static final String SCHEMA = "report_test_" + UUID.randomUUID().toString().replace("-", "");

    private static PGSimpleDataSource database(String schema) {
        PGSimpleDataSource db = new PGSimpleDataSource();
        db.setURL(System.getenv("REPORT_TEST_JDBC_URL"));
        db.setCurrentSchema(schema);
        return db;
    }

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) {
        PGSimpleDataSource db = database(SCHEMA);
        registry.add("spring.datasource.url", db::getURL);
        registry.add("spring.datasource.username", db::getUser);
        registry.add("spring.datasource.password", db::getPassword);
    }

    @BeforeAll
    static void createSchema() throws IOException {
        new JdbcTemplate(database(null)).execute("CREATE SCHEMA " + SCHEMA);
        JdbcTemplate jdbc = new JdbcTemplate(database(SCHEMA));
        Path sql = Path.of("..", "..", "infra", "postgres", "sql");
        jdbc.execute(Files.readString(sql.resolve("common/inbox_events.sql")));
        jdbc.execute(Files.readString(sql.resolve("07_report.sql")));
        jdbc.execute(Files.readString(sql.resolve("07_report_payment_methods.sql")));
    }

    @AfterAll
    static void removeSchema() {
        new JdbcTemplate(database(null)).execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
    }
}
