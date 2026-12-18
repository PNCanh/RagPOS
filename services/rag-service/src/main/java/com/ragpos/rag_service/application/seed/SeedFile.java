package com.ragpos.rag_service.application.seed;

import java.time.LocalDate;
import java.util.List;

/** Shape of one legal-seed JSON file (one document, its node tree and the relations it declares). */
public record SeedFile(SeedDocument document, List<SeedNode> nodes, List<SeedRelation> relations) {

    public record SeedDocument(String docNumber, String title, String docType, String field, String issuer,
                               LocalDate issuedDate, LocalDate effectiveDate, String effectiveStatus, String sourceUrl,
                               String summary) {
    }

    public record SeedNode(String key, String parent, String level, String label, String heading, String content) {
    }

    public record SeedRelation(String fromKey, String type, String toDocNumber, String toKey, String note) {
    }
}
