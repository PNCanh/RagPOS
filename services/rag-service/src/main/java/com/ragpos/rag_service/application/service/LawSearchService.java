package com.ragpos.rag_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.adapter.out.persistence.LegalGraphRepository;
import com.ragpos.rag_service.adapter.out.persistence.LegalGraphRepository.Filters;
import com.ragpos.rag_service.adapter.out.persistence.LegalGraphRepository.FullTextHit;
import com.ragpos.rag_service.adapter.out.persistence.LegalGraphRepository.RefRow;
import com.ragpos.rag_service.adapter.out.persistence.LegalGraphRepository.SemanticHit;
import com.ragpos.rag_service.application.port.out.EmbeddingPort;
import com.ragpos.rag_service.application.query.LawViews.SearchHit;
import com.ragpos.rag_service.application.query.LawViews.SearchResult;
import com.ragpos.rag_service.configuration.LawProperties;
import com.ragpos.rag_service.domain.model.VietnameseText;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hybrid retrieval over the legal graph: accent-insensitive full text (always) and cosine similarity over embeddings
 * (when a model is configured), fused by reciprocal rank. A document number in the query ("40/2021") also pulls that
 * document's articles. When both an article and one of its own clauses match, only the clause is kept.
 * <p>The relaxed form (used by the assistant for natural-language questions) does not require every word: significant
 * words are weighted by rarity and a node qualifies with half of the total weight, so "Hạn nộp lệ phí môn bài hằng năm
 * là khi nào?" finds the clause about the deadline while one shared common word is not a hit.
 */
@Service
public class LawSearchService {

    private static final Logger log = LoggerFactory.getLogger(LawSearchService.class);
    private static final Pattern DOC_NUMBER = Pattern.compile("(\\d{1,4})/(\\d{4})");
    private static final int RRF_K = 60;
    private static final int MAX_LIMIT = 50;

    private final LegalGraphRepository repository;
    private final EmbeddingPort embeddings;
    private final LawProperties properties;

    public LawSearchService(LegalGraphRepository repository, EmbeddingPort embeddings, LawProperties properties) {
        this.repository = repository;
        this.embeddings = embeddings;
        this.properties = properties;
    }

    public SearchResult search(String query, Filters filters, Integer limit) {
        return search(query, filters, limit, false);
    }

    public SearchResult search(String query, Filters filters, Integer limit, boolean relaxed) {
        if (query == null || query.isBlank()) {
            throw DomainException.badRequest("QUERY_REQUIRED", "Nhập từ khóa, số hiệu văn bản hoặc khái niệm cần tra cứu.");
        }
        String q = query.trim();
        int size = limit == null ? 10 : Math.min(Math.max(limit, 1), MAX_LIMIT);
        int candidates = Math.max(properties.getCandidatesPerRetriever(), size);

        Map<UUID, Double> scores = new LinkedHashMap<>();
        Map<UUID, Set<String>> matchedBy = new HashMap<>();
        Map<UUID, String> snippets = new HashMap<>();

        List<FullTextHit> fullText = relaxed
                ? repository.fullTextByTerms(VietnameseText.significantWords(q), filters, candidates)
                : repository.fullText(q, filters, candidates);
        for (int i = 0; i < fullText.size(); i++) {
            FullTextHit hit = fullText.get(i);
            fuse(scores, matchedBy, hit.nodeId(), i, "FULL_TEXT");
            snippets.put(hit.nodeId(), hit.snippet());
        }

        boolean semantic = false;
        if (embeddings.enabled()) {
            try {
                float[] vector = embeddings.embed(List.of(q)).get(0);
                List<SemanticHit> similar = repository.semantic(vector, filters, properties.getMinSimilarity(), candidates);
                for (int i = 0; i < similar.size(); i++) {
                    fuse(scores, matchedBy, similar.get(i).nodeId(), i, "SEMANTIC");
                }
                semantic = true;
            } catch (DomainException e) {
                log.warn("Semantic search skipped: {}", e.getMessage());
            }
        }

        Matcher number = DOC_NUMBER.matcher(q);
        if (number.find()) {
            List<RefRow> articles = repository.articlesOfDocumentNumber(number.group(1) + "/" + number.group(2), filters, candidates);
            for (int i = 0; i < articles.size(); i++) {
                fuse(scores, matchedBy, articles.get(i).ref().nodeId(), i, "DOC_NUMBER");
            }
        }

        Map<UUID, RefRow> refs = repository.refs(scores.keySet());
        // Collapse parent/child pairs: the clause is the more precise citation.
        Set<UUID> parentsOfHits = new HashSet<>();
        for (UUID id : scores.keySet()) {
            RefRow row = refs.get(id);
            if (row != null && row.parentId() != null && scores.containsKey(row.parentId())) {
                parentsOfHits.add(row.parentId());
            }
        }

        List<SearchHit> hits = new ArrayList<>();
        scores.entrySet().stream()
                .filter(e -> refs.containsKey(e.getKey()) && !parentsOfHits.contains(e.getKey()))
                .sorted(Map.Entry.<UUID, Double>comparingByValue(Comparator.reverseOrder()))
                .limit(size)
                .forEach(e -> {
                    RefRow row = refs.get(e.getKey());
                    String snippet = snippets.getOrDefault(e.getKey(), excerpt(row.content()));
                    Set<String> sources = matchedBy.get(e.getKey());
                    String by = sources.contains("FULL_TEXT") && sources.contains("SEMANTIC") ? "BOTH"
                            : sources.contains("FULL_TEXT") ? "FULL_TEXT"
                            : sources.contains("SEMANTIC") ? "SEMANTIC" : "DOC_NUMBER";
                    hits.add(new SearchHit(row.ref(), snippet, round(e.getValue()), by));
                });
        return new SearchResult(q, semantic, hits.size(), hits);
    }

    private static void fuse(Map<UUID, Double> scores, Map<UUID, Set<String>> matchedBy, UUID nodeId, int rank, String source) {
        scores.merge(nodeId, 1.0 / (RRF_K + rank + 1), Double::sum);
        matchedBy.computeIfAbsent(nodeId, k -> new HashSet<>()).add(source);
    }

    private static String excerpt(String content) {
        if (content == null) return "";
        String flat = content.replaceAll("\\s+", " ").trim();
        return flat.length() <= 240 ? flat : flat.substring(0, 240).trim() + "…";
    }

    private static double round(double value) {
        return Math.round(value * 10_000) / 10_000.0;
    }
}
