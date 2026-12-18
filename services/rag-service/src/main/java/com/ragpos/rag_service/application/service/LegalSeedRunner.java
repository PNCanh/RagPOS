package com.ragpos.rag_service.application.service;

import com.ragpos.rag_service.configuration.LawProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Loads the seed at startup so a fresh stack answers legal queries at once. Ingestion errors stop the service (a broken
 * seed is a build defect); embedding errors only log, since the service works on full-text search alone.
 */
@Component
public class LegalSeedRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LegalSeedRunner.class);

    private final LegalSeedIngestionService ingestion;
    private final LawProperties properties;

    public LegalSeedRunner(LegalSeedIngestionService ingestion, LawProperties properties) {
        this.ingestion = ingestion;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!properties.isSeedOnStartup()) {
            return;
        }
        ingestion.ingest();
        try {
            ingestion.embedMissing();
        } catch (RuntimeException e) {
            log.warn("Embeddings not refreshed at startup; full-text search still works: {}", e.getMessage());
        }
    }
}
