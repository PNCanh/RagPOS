package com.ragpos.rag_service.application.service;

import com.ragpos.rag_service.adapter.out.persistence.LegalGraphRepository;
import com.ragpos.rag_service.adapter.out.persistence.LegalGraphRepository.EmbeddingTask;
import com.ragpos.rag_service.adapter.out.persistence.LegalGraphRepository.SeedState;
import com.ragpos.rag_service.application.port.out.EmbeddingPort;
import com.ragpos.rag_service.application.query.LawViews.IngestSummary;
import com.ragpos.rag_service.application.seed.SeedFile;
import com.ragpos.rag_service.application.seed.SeedFile.SeedNode;
import com.ragpos.rag_service.application.seed.SeedFile.SeedRelation;
import com.ragpos.rag_service.application.seed.SeedValidator;
import com.ragpos.rag_service.configuration.LawProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * ETL of the legal seed (SRS 2.2.5 "dữ liệu pháp luật được trích xuất và lưu chuẩn hóa"): each JSON file is one
 * document. Unchanged files (same SHA-256) are skipped; a changed file replaces the document's tree and bumps its
 * source_version so later citations can tell which text they quoted. Relations are resolved after every document is in.
 * Embeddings are filled afterwards, only when a model is configured, and never block ingestion.
 */
@Service
public class LegalSeedIngestionService {

    private static final Logger log = LoggerFactory.getLogger(LegalSeedIngestionService.class);
    private static final int EMBED_BATCH = 32;

    private final LegalGraphRepository repository;
    private final EmbeddingPort embeddings;
    private final LawProperties properties;
    private final ObjectMapper objectMapper;

    public LegalSeedIngestionService(LegalGraphRepository repository, EmbeddingPort embeddings, LawProperties properties,
                                     ObjectMapper objectMapper) {
        this.repository = repository;
        this.embeddings = embeddings;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public record LoadedSeed(String fileName, SeedFile file, String hash) {
    }

    /** Reads and validates every seed file; a single invalid file fails the whole load so the dataset stays coherent. */
    public List<LoadedSeed> loadSeeds() {
        Resource[] resources;
        try {
            resources = new PathMatchingResourcePatternResolver().getResources(properties.getSeedLocation());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Arrays.sort(resources, Comparator.comparing(Resource::getFilename, Comparator.nullsLast(Comparator.naturalOrder())));
        List<LoadedSeed> seeds = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (Resource resource : resources) {
            String name = resource.getFilename() == null ? resource.getDescription() : resource.getFilename();
            try {
                byte[] bytes = resource.getContentAsByteArray();
                SeedFile file = objectMapper.readValue(bytes, SeedFile.class);
                problems.addAll(SeedValidator.validate(name, file));
                seeds.add(new LoadedSeed(name, file, sha256(bytes)));
            } catch (IOException | RuntimeException e) {
                problems.add(name + ": cannot parse (" + e.getMessage() + ")");
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Legal seed is invalid:\n" + String.join("\n", problems));
        }
        return seeds;
    }

    @Transactional
    public IngestSummary ingest() {
        List<LoadedSeed> seeds = loadSeeds();
        int loaded = 0;
        int skipped = 0;
        int nodeCount = 0;
        for (LoadedSeed seed : seeds) {
            Optional<SeedState> state = repository.seedState(seed.file().document().docNumber());
            if (state.isPresent() && seed.hash().equals(state.get().seedHash())) {
                skipped++;
                continue;
            }
            UUID documentId;
            int version;
            if (state.isPresent()) {
                version = state.get().sourceVersion() + 1;
                documentId = state.get().documentId();
                repository.deleteNodes(documentId);
                repository.updateDocument(documentId, seed.file().document(), seed.hash(), version);
                log.info("Legal seed {} changed; reloading {} as version {}", seed.fileName(), seed.file().document().docNumber(), version);
            } else {
                version = 1;
                documentId = repository.insertDocument(seed.file().document(), seed.hash());
            }
            nodeCount += insertTree(documentId, seed.file().nodes(), version);
            loaded++;
        }
        int relationCount = 0;
        List<String> unresolved = new ArrayList<>();
        for (LoadedSeed seed : seeds) {
            if (seed.file().relations() == null) continue;
            String docNumber = seed.file().document().docNumber();
            for (SeedRelation relation : seed.file().relations()) {
                Optional<UUID> from = repository.nodeId(docNumber, relation.fromKey());
                Optional<UUID> to = repository.nodeId(relation.toDocNumber(), relation.toKey());
                if (from.isEmpty() || to.isEmpty() || from.get().equals(to.get())) {
                    unresolved.add(docNumber + " " + relation.fromKey() + " -" + relation.type() + "-> " + relation.toDocNumber() + " " + relation.toKey());
                    continue;
                }
                repository.insertRelation(from.get(), to.get(), relation.type(), relation.note());
                relationCount++;
            }
        }
        if (!unresolved.isEmpty()) {
            log.warn("Legal seed: {} relation(s) point at nodes that are not in the seed: {}", unresolved.size(), unresolved);
        }
        log.info("Legal seed: {} document(s) loaded, {} unchanged, {} node(s), {} relation(s)", loaded, skipped, nodeCount, relationCount);
        return new IngestSummary(loaded, skipped, nodeCount, relationCount, unresolved, 0);
    }

    /** Parents may appear anywhere in the file: nodes are inserted in passes until every parent is known. */
    private int insertTree(UUID documentId, List<SeedNode> nodes, int version) {
        Map<String, UUID> ids = new HashMap<>();
        Map<String, String> paths = new HashMap<>();
        List<SeedNode> pending = new ArrayList<>(nodes);
        int position = 0;
        while (!pending.isEmpty()) {
            List<SeedNode> next = new ArrayList<>();
            for (SeedNode node : pending) {
                if (node.parent() != null && !ids.containsKey(node.parent())) {
                    next.add(node);
                    continue;
                }
                String path = node.parent() == null ? node.label() : paths.get(node.parent()) + " › " + node.label();
                UUID parentId = node.parent() == null ? null : ids.get(node.parent());
                UUID id = repository.insertNode(documentId, parentId, node.key(), node.level(), node.label(), node.heading(),
                        node.content(), path, position++, version);
                ids.put(node.key(), id);
                paths.put(node.key(), path);
            }
            if (next.size() == pending.size()) {
                throw new IllegalStateException("Legal seed: parent cycle among " + next.stream().map(SeedNode::key).toList());
            }
            pending = next;
        }
        return position;
    }

    /** Embeds nodes that have none for the configured model; returns how many were embedded (0 without a model). */
    public int embedMissing() {
        if (!embeddings.enabled()) {
            return 0;
        }
        int total = 0;
        while (true) {
            List<EmbeddingTask> batch = repository.nodesWithoutEmbedding(embeddings.modelName(), EMBED_BATCH);
            if (batch.isEmpty()) break;
            List<float[]> vectors = embeddings.embed(batch.stream().map(EmbeddingTask::text).toList());
            for (int i = 0; i < batch.size(); i++) {
                repository.saveEmbedding(batch.get(i).nodeId(), vectors.get(i), embeddings.modelName());
            }
            total += batch.size();
        }
        if (total > 0) {
            log.info("Legal seed: embedded {} node(s) with {}", total, embeddings.modelName());
        }
        return total;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }
}
