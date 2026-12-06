package com.ragpos.rag_service.application.query;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Read models of the legal graph returned by /api/law. */
public final class LawViews {

    private LawViews() {
    }

    public record DocumentView(UUID documentId, String docNumber, String title, String docType, String field, String issuer,
                               LocalDate issuedDate, LocalDate effectiveDate, String effectiveStatus, String sourceUrl,
                               String summary, int sourceVersion, int articleCount) {
    }

    public record NodeView(UUID nodeId, UUID documentId, UUID parentId, String nodeKey, String level, String label,
                           String heading, String content, String path, int position) {
    }

    /** Enough of a node to cite it: which document (and its status), which article, where in the tree. */
    public record NodeRef(UUID nodeId, UUID documentId, String docNumber, String docTitle, String docType, String field,
                          String effectiveStatus, int sourceVersion, String level, String label, String heading, String path) {
    }

    public record RelationView(UUID relationId, String relationType, String note, NodeRef from, NodeRef to) {
    }

    public record DocumentDetail(DocumentView document, List<NodeView> nodes, List<RelationView> relations) {
    }

    public record NodeDetail(NodeView node, DocumentView document, List<NodeView> ancestors, List<NodeView> children,
                             List<RelationView> relations) {
    }

    /** matchedBy: FULL_TEXT, SEMANTIC, BOTH or DOC_NUMBER. Snippet marks matches with [[ ]]. */
    public record SearchHit(NodeRef node, String snippet, double score, String matchedBy) {
    }

    public record SearchResult(String query, boolean semantic, int total, List<SearchHit> hits) {
    }

    public record IngestSummary(int documentsLoaded, int documentsSkipped, int nodes, int relations,
                                List<String> unresolvedRelations, int embedded) {
    }
}
