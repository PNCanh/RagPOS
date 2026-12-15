package com.ragpos.rag_service;

import com.ragpos.rag_service.application.port.out.EmbeddingPort;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Deterministic "embeddings": a hashed bag of unaccented words in 1536 dimensions, so texts sharing words are close
 * under cosine distance. Exercises the vector path (literals, HNSW index, fusion) without any external model.
 */
@TestConfiguration
public class StubEmbeddingConfig {

    public static final int DIMENSION = 1536;

    @Bean
    @Primary
    public EmbeddingPort stubEmbeddings() {
        return new EmbeddingPort() {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public String modelName() {
                return "stub-bag-of-words";
            }

            @Override
            public List<float[]> embed(List<String> texts) {
                List<float[]> vectors = new ArrayList<>(texts.size());
                for (String text : texts) {
                    vectors.add(vectorOf(text));
                }
                return vectors;
            }
        };
    }

    static float[] vectorOf(String text) {
        float[] vector = new float[DIMENSION];
        String folded = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
        for (String word : folded.split("[^\\p{L}\\p{N}]+")) {
            if (word.isBlank()) continue;
            vector[Math.floorMod(word.hashCode(), DIMENSION)] += 1f;
        }
        double norm = 0;
        for (float v : vector) norm += v * v;
        norm = Math.sqrt(norm);
        if (norm == 0) {
            vector[0] = 1f;
            return vector;
        }
        for (int i = 0; i < vector.length; i++) vector[i] = (float) (vector[i] / norm);
        return vector;
    }
}
