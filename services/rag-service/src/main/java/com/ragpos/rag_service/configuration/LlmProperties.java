package com.ragpos.rag_service.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** OpenAI-compatible endpoint (OpenAI, Gemini's compatibility layer, a local server). Empty api-key disables it. */
@ConfigurationProperties(prefix = "ragpos.llm")
public class LlmProperties {

    private String apiKey = "";
    private String baseUrl = "https://api.openai.com";
    private String embeddingsPath = "/v1/embeddings";
    private String chatPath = "/v1/chat/completions";
    private String embeddingModel = "text-embedding-3-small";
    private int embeddingDimension = 1536;
    private String chatModel = "gpt-4o-mini";

    public boolean isEnabled() {
        return apiKey != null && !apiKey.isBlank();
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getEmbeddingsPath() {
        return embeddingsPath;
    }

    public void setEmbeddingsPath(String embeddingsPath) {
        this.embeddingsPath = embeddingsPath;
    }

    public String getChatPath() {
        return chatPath;
    }

    public void setChatPath(String chatPath) {
        this.chatPath = chatPath;
    }

    public String getEmbeddingModel() {
        return embeddingModel;
    }

    public void setEmbeddingModel(String embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    public int getEmbeddingDimension() {
        return embeddingDimension;
    }

    public void setEmbeddingDimension(int embeddingDimension) {
        this.embeddingDimension = embeddingDimension;
    }

    public String getChatModel() {
        return chatModel;
    }

    public void setChatModel(String chatModel) {
        this.chatModel = chatModel;
    }
}
