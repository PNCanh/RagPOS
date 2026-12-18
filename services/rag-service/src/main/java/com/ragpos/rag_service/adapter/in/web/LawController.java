package com.ragpos.rag_service.adapter.in.web;

import com.ragpos.common.security.AuthenticatedPrincipal;
import com.ragpos.common.security.RequirePermission;
import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.application.query.LawViews.DocumentDetail;
import com.ragpos.rag_service.application.query.LawViews.DocumentView;
import com.ragpos.rag_service.application.query.LawViews.IngestSummary;
import com.ragpos.rag_service.application.query.LawViews.NodeDetail;
import com.ragpos.rag_service.application.query.LawViews.SearchResult;
import com.ragpos.rag_service.application.service.LawQueryService;
import com.ragpos.rag_service.application.service.LawSearchService;
import com.ragpos.rag_service.application.service.LegalSeedIngestionService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** SRS 2.2.5.1 "Tra cứu luật": search, filter and browse the legal graph. Every signed-in role holds law.access. */
@RestController
@RequestMapping("/api/law")
@RequirePermission("law.access")
public class LawController {

    private final LawQueryService queries;
    private final LawSearchService search;
    private final LegalSeedIngestionService ingestion;

    public LawController(LawQueryService queries, LawSearchService search, LegalSeedIngestionService ingestion) {
        this.queries = queries;
        this.search = search;
        this.ingestion = ingestion;
    }

    @GetMapping("/documents")
    public List<DocumentView> documents(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String field,
            @RequestParam(required = false) String status
    ) {
        return queries.documents(q, LawQueryService.filters(type, field, status));
    }

    @GetMapping("/documents/{documentId}")
    public DocumentDetail document(@PathVariable UUID documentId) {
        return queries.document(documentId);
    }

    @GetMapping("/nodes/{nodeId}")
    public NodeDetail node(@PathVariable UUID nodeId) {
        return queries.node(nodeId);
    }

    @GetMapping("/search")
    public SearchResult search(
            @RequestParam String q,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String field,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Integer limit
    ) {
        return search.search(q, LawQueryService.filters(type, field, status), limit);
    }

    /** Re-reads the seed files (unchanged documents are skipped) and embeds what is missing. System admin only. */
    @PostMapping("/admin/reingest")
    public IngestSummary reingest(AuthenticatedPrincipal principal) {
        if (!principal.isSystemAdmin()) {
            throw DomainException.forbidden("SYSTEM_ADMIN_REQUIRED", "Chỉ Admin hệ thống được nạp lại dữ liệu luật.");
        }
        IngestSummary summary = ingestion.ingest();
        int embedded = ingestion.embedMissing();
        return new IngestSummary(summary.documentsLoaded(), summary.documentsSkipped(), summary.nodes(), summary.relations(),
                summary.unresolvedRelations(), embedded);
    }
}
