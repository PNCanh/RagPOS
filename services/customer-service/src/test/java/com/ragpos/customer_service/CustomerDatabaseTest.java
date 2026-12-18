package com.ragpos.customer_service;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;

/** Real PostgreSQL with the production customer_db DDL. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class CustomerDatabaseTest {
}
