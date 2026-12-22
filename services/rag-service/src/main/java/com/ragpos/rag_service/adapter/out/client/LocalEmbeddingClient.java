package com.ragpos.rag_service.adapter.out.client;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.application.port.out.EmbeddingPort;
import com.ragpos.rag_service.configuration.EmbeddingProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Sentence embeddings computed in-process with paraphrase-multilingual-MiniLM-L12-v2 (ONNX, int8): tokens are run
 * through the model, the token vectors are mean-pooled over the attention mask and L2-normalised, as
 * sentence-transformers does. No text leaves the service. Disabled (full-text search only) when the model folder is missing.
 */
@Component
public class LocalEmbeddingClient implements EmbeddingPort {

    private static final Logger log = LoggerFactory.getLogger(LocalEmbeddingClient.class);

    public static final String MODEL_NAME = "paraphrase-multilingual-MiniLM-L12-v2-int8";
    public static final int DIMENSION = 384;
    static final String MODEL_FILE = "model_quantized.onnx";
    static final String TOKENIZER_FILE = "tokenizer.json";

    private final OrtEnvironment environment;
    private final OrtSession session;
    private final HuggingFaceTokenizer tokenizer;

    public LocalEmbeddingClient(EmbeddingProperties properties) {
        Path dir = Path.of(properties.getModelDir());
        Path model = dir.resolve(MODEL_FILE);
        Path tokens = dir.resolve(TOKENIZER_FILE);
        if (!Files.isRegularFile(model) || !Files.isRegularFile(tokens)) {
            log.warn("Embedding model not found in {} ({} and {}); document search uses full text only",
                    dir.toAbsolutePath(), MODEL_FILE, TOKENIZER_FILE);
            this.environment = null;
            this.session = null;
            this.tokenizer = null;
            return;
        }
        try {
            this.environment = OrtEnvironment.getEnvironment();
            this.session = environment.createSession(model.toString(), new OrtSession.SessionOptions());
            this.tokenizer = HuggingFaceTokenizer.newInstance(tokens, Map.of(
                    "truncation", "true", "padding", "true", "maxLength", String.valueOf(properties.getMaxTokens())));
            log.info("Embedding model loaded from {}", dir.toAbsolutePath());
        } catch (OrtException | IOException e) {
            throw new IllegalStateException("Cannot load the embedding model from " + dir.toAbsolutePath(), e);
        }
    }

    @Override
    public boolean enabled() {
        return session != null;
    }

    @Override
    public String modelName() {
        return MODEL_NAME;
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        if (!enabled()) {
            throw new IllegalStateException("Embedding model is not configured");
        }
        if (texts.isEmpty()) return List.of();
        Encoding[] encodings = tokenizer.batchEncode(texts);
        int batch = encodings.length;
        int length = encodings[0].getIds().length;
        long[][] ids = new long[batch][];
        long[][] mask = new long[batch][];
        long[][] types = new long[batch][];
        for (int i = 0; i < batch; i++) {
            ids[i] = encodings[i].getIds();
            mask[i] = encodings[i].getAttentionMask();
            types[i] = new long[length];
        }
        Map<String, OnnxTensor> inputs = new HashMap<>();
        try {
            inputs.put("input_ids", OnnxTensor.createTensor(environment, ids));
            inputs.put("attention_mask", OnnxTensor.createTensor(environment, mask));
            if (session.getInputNames().contains("token_type_ids")) {
                inputs.put("token_type_ids", OnnxTensor.createTensor(environment, types));
            }
            try (OrtSession.Result result = session.run(inputs)) {
                float[][][] hidden = (float[][][]) result.get(0).getValue();
                List<float[]> vectors = new ArrayList<>(batch);
                for (int i = 0; i < batch; i++) vectors.add(meanPool(hidden[i], mask[i]));
                return vectors;
            }
        } catch (OrtException e) {
            log.warn("Embedding failed: {}", e.getMessage());
            throw DomainException.serviceUnavailable("EMBEDDING_UNAVAILABLE", "Không tính được vector cho văn bản.");
        } finally {
            inputs.values().forEach(OnnxTensor::close);
        }
    }

    private static float[] meanPool(float[][] tokens, long[] mask) {
        float[] vector = new float[DIMENSION];
        int count = 0;
        for (int t = 0; t < tokens.length; t++) {
            if (mask[t] == 0) continue;
            count++;
            for (int d = 0; d < DIMENSION; d++) vector[d] += tokens[t][d];
        }
        double norm = 0;
        for (int d = 0; d < DIMENSION; d++) {
            vector[d] /= Math.max(count, 1);
            norm += vector[d] * vector[d];
        }
        norm = Math.sqrt(norm);
        if (norm > 0) {
            for (int d = 0; d < DIMENSION; d++) vector[d] = (float) (vector[d] / norm);
        }
        return vector;
    }

    @PreDestroy
    void close() throws OrtException {
        if (session != null) session.close();
        if (tokenizer != null) tokenizer.close();
    }
}
