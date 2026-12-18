package com.ragpos.rag_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.adapter.out.persistence.LegalGraphRepository;
import com.ragpos.rag_service.adapter.out.persistence.LegalGraphRepository.Filters;
import com.ragpos.rag_service.application.query.LawViews.DocumentDetail;
import com.ragpos.rag_service.application.query.LawViews.DocumentView;
import com.ragpos.rag_service.application.query.LawViews.NodeDetail;
import com.ragpos.rag_service.application.query.LawViews.NodeView;
import com.ragpos.rag_service.domain.model.LegalEnums.DocType;
import com.ragpos.rag_service.domain.model.LegalEnums.EffectiveStatus;
import com.ragpos.rag_service.domain.model.LegalEnums.Field;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/** Browsing the legal graph: document list with filters, one document's tree, one article/clause with its context. */
@Service
public class LawQueryService {

    private final LegalGraphRepository repository;

    public LawQueryService(LegalGraphRepository repository) {
        this.repository = repository;
    }

    public List<DocumentView> documents(String q, Filters filters) {
        return repository.documents(q, filters);
    }

    public DocumentDetail document(UUID documentId) {
        DocumentView document = repository.document(documentId)
                .orElseThrow(() -> DomainException.notFound("DOCUMENT_NOT_FOUND", "Không tìm thấy văn bản."));
        return new DocumentDetail(document, repository.nodes(documentId), repository.relationsOfDocument(documentId));
    }

    public NodeDetail node(UUID nodeId) {
        NodeView node = repository.node(nodeId)
                .orElseThrow(() -> DomainException.notFound("NODE_NOT_FOUND", "Không tìm thấy điều khoản."));
        DocumentView document = repository.document(node.documentId())
                .orElseThrow(() -> DomainException.notFound("DOCUMENT_NOT_FOUND", "Không tìm thấy văn bản."));
        return new NodeDetail(node, document, repository.ancestors(nodeId), repository.children(nodeId), repository.relationsOfNode(nodeId));
    }

    /** Query-string filters arrive as text; anything outside the vocabulary is a 400, not a 500. */
    public static Filters filters(String type, String field, String status) {
        return new Filters(
                parse(type, DocType.class, "type"),
                parse(field, Field.class, "field"),
                parse(status, EffectiveStatus.class, "status"));
    }

    private static <E extends Enum<E>> String parse(String value, Class<E> enumType, String name) {
        if (value == null || value.isBlank()) return null;
        try {
            return Enum.valueOf(enumType, value.trim().toUpperCase()).name();
        } catch (IllegalArgumentException e) {
            throw DomainException.badRequest("INVALID_FILTER", "Giá trị lọc '" + name + "' không hợp lệ: " + value + ".");
        }
    }
}
