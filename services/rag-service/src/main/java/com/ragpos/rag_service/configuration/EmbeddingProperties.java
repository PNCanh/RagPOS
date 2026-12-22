package com.ragpos.rag_service.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The local sentence-embedding model: a folder holding {@code model_quantized.onnx} and {@code tokenizer.json} of
 * paraphrase-multilingual-MiniLM-L12-v2 (384 dimensions). Without the folder, search runs on full text only.
 */
@ConfigurationProperties(prefix = "ragpos.embedding")
public class EmbeddingProperties {

    private String modelDir = "models/paraphrase-multilingual-MiniLM-L12-v2";
    /** The model was trained on 128 tokens; longer text is truncated. */
    private int maxTokens = 128;

    public String getModelDir() {
        return modelDir;
    }

    public void setModelDir(String modelDir) {
        this.modelDir = modelDir;
    }

    public int getMaxTokens() {
        return maxTokens;
    }

    public void setMaxTokens(int maxTokens) {
        this.maxTokens = maxTokens;
    }
}
