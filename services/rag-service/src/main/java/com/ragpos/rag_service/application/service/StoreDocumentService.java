package com.ragpos.rag_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.adapter.out.persistence.StoreDocumentRepository;
import com.ragpos.rag_service.adapter.out.persistence.StoreDocumentRepository.ChunkRow;
import com.ragpos.rag_service.application.document.DocumentText;
import com.ragpos.rag_service.application.document.DocumentText.Chunk;
import com.ragpos.rag_service.application.document.DocumentText.FileType;
import com.ragpos.rag_service.application.port.out.EmbeddingPort;
import com.ragpos.rag_service.application.query.StoreDocumentViews.StoreDocumentView;
import com.ragpos.rag_service.configuration.RetrievalProperties;
import com.ragpos.rag_service.domain.model.VietnameseText;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.dao.DuplicateKeyException;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Documents an owner uploads so the assistant can answer from them, as LAW (văn bản pháp luật) or STORE (tài liệu cửa
 * hàng): the text is extracted, split into passages and embedded by the local model (without it, or if embedding
 * fails, the passages are still found by full text).
 */
@Service
public class StoreDocumentService {

    private static final Logger log = LoggerFactory.getLogger(StoreDocumentService.class);

    public static final long MAX_BYTES = 10L * 1024 * 1024;
    public static final String LAW = "LAW";
    public static final String STORE = "STORE";
    static final int MAX_CHUNKS = 4000;
    private static final int MAX_FILE_NAME = 255;
    private static final int EMBED_BATCH = 32;
    private static final int RRF_K = 60;

    private final StoreDocumentRepository repository;
    private final EmbeddingPort embeddings;
    private final RetrievalProperties properties;

    public StoreDocumentService(StoreDocumentRepository repository, EmbeddingPort embeddings, RetrievalProperties properties) {
        this.repository = repository;
        this.embeddings = embeddings;
        this.properties = properties;
    }

    public List<StoreDocumentView> list(UUID tenantId) {
        return repository.list(tenantId);
    }

    /** Not transactional: extraction and embedding happen before the single insert transaction in the repository. */
    public StoreDocumentView upload(UUID tenantId, UUID userId, String fileName, String category, byte[] bytes) {
        if (!LAW.equals(category) && !STORE.equals(category)) {
            throw DomainException.badRequest("CATEGORY_REQUIRED", "Chọn loại tài liệu: văn bản pháp luật (LAW) hoặc tài liệu cửa hàng (STORE).");
        }
        String name = fileName == null ? "" : fileName.replaceAll("[\\\\/]", "_").strip();
        if (name.isEmpty() || name.length() > MAX_FILE_NAME) {
            throw DomainException.badRequest("FILE_NAME_REQUIRED", "Tên tệp phải có từ 1 đến " + MAX_FILE_NAME + " ký tự.");
        }
        if (bytes == null || bytes.length == 0) {
            throw DomainException.badRequest("FILE_EMPTY", "Tệp không có nội dung.");
        }
        if (bytes.length > MAX_BYTES) {
            throw DomainException.badRequest("FILE_TOO_LARGE", "Tệp tối đa 10 MB.");
        }
        FileType type = DocumentText.typeOf(name);
        String sha256 = sha256(bytes);
        if (repository.exists(tenantId, sha256)) {
            throw DomainException.conflict("DOCUMENT_EXISTS", "Tệp này đã được tải lên trước đó.");
        }
        List<Chunk> chunks = DocumentText.chunk(DocumentText.extract(type, bytes));
        if (chunks.isEmpty()) {
            throw DomainException.badRequest("NO_TEXT", "Không tìm thấy chữ trong tệp. Tệp PDF dạng ảnh scan cần được chuyển sang văn bản trước.");
        }
        if (chunks.size() > MAX_CHUNKS) {
            throw DomainException.badRequest("FILE_TOO_LONG", "Tệp quá dài. Hãy chia nhỏ tệp (tối đa khoảng 2 triệu ký tự).");
        }
        List<float[]> vectors = embed(chunks);
        UUID documentId;
        try {
            documentId = repository.insert(tenantId, userId, name, category, type.name(), bytes.length, sha256, chunks, vectors,
                    vectors == null ? null : embeddings.modelName());
        } catch (DuplicateKeyException e) {
            throw DomainException.conflict("DOCUMENT_EXISTS", "Tệp này đã được tải lên trước đó.");
        }
        return repository.find(tenantId, documentId).orElseThrow();
    }

    private List<float[]> embed(List<Chunk> chunks) {
        if (!embeddings.enabled()) return null;
        try {
            List<float[]> vectors = new ArrayList<>(chunks.size());
            for (int from = 0; from < chunks.size(); from += EMBED_BATCH) {
                List<String> texts = chunks.subList(from, Math.min(chunks.size(), from + EMBED_BATCH)).stream().map(Chunk::content).toList();
                vectors.addAll(embeddings.embed(texts));
            }
            return vectors;
        } catch (DomainException e) {
            log.warn("Store document stored without embeddings (full-text search only): {}", e.getMessage());
            return null;
        }
    }

    public void delete(UUID tenantId, UUID documentId) {
        if (!repository.delete(tenantId, documentId)) {
            throw DomainException.notFound("DOCUMENT_NOT_FOUND", "Không tìm thấy tài liệu.");
        }
    }

    /** Hybrid retrieval over the tenant's passages of the given categories: full text and vector neighbours fused by reciprocal rank. */
    public List<ChunkRow> search(UUID tenantId, Set<String> categories, String query, int limit) {
        if (query == null || query.isBlank() || categories.isEmpty()) return List.of();
        int candidates = properties.getCandidatesPerRetriever();
        Map<UUID, Double> scores = new LinkedHashMap<>();
        List<UUID> fullText = repository.fullTextByTerms(tenantId, categories, VietnameseText.significantWords(query), candidates);
        for (int i = 0; i < fullText.size(); i++) scores.merge(fullText.get(i), 1.0 / (RRF_K + i + 1), Double::sum);
        if (embeddings.enabled()) {
            try {
                float[] vector = embeddings.embed(List.of(query)).get(0);
                List<UUID> similar = repository.semantic(tenantId, categories, vector, embeddings.modelName(), properties.getMinSimilarity(), candidates);
                for (int i = 0; i < similar.size(); i++) scores.merge(similar.get(i), 1.0 / (RRF_K + i + 1), Double::sum);
            } catch (DomainException e) {
                log.warn("Semantic search of store documents skipped: {}", e.getMessage());
            }
        }
        List<UUID> best = scores.entrySet().stream()
                .sorted(Map.Entry.<UUID, Double>comparingByValue().reversed())
                .limit(limit).map(Map.Entry::getKey).toList();
        return repository.chunks(tenantId, best);
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
