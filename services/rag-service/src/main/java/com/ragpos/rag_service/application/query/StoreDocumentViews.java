package com.ragpos.rag_service.application.query;

import java.time.OffsetDateTime;
import java.util.UUID;

/** Read models of the documents an owner uploads for the assistant (/api/knowledge/documents). */
public final class StoreDocumentViews {

    private StoreDocumentViews() {
    }

    /**
     * category: LAW (văn bản pháp luật) or STORE (tài liệu cửa hàng); fileType: PDF, DOCX, XLSX or TXT;
     * chunkCount: passages the assistant can retrieve from it.
     */
    public record StoreDocumentView(UUID documentId, String fileName, String category, String fileType, long sizeBytes, int chunkCount,
                                    UUID uploadedBy, OffsetDateTime createdAt) {
    }
}
