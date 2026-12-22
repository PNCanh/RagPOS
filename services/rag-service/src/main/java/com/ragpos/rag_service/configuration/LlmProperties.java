package com.ragpos.rag_service.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Arrays;
import java.util.List;

/**
 * OpenAI-compatible chat endpoint (OpenAI, Cloudflare Workers AI, a local server...). For Cloudflare: base-url
 * https://api.cloudflare.com/client/v4/accounts/{account_id}/ai, chat-path /v1/chat/completions, a model such as
 * {@code @cf/meta/llama-3.3-70b-instruct-fp8-fast}, and gateway-id to route through AI Gateway. chat-model may list
 * several models separated by commas: the next one is tried when one fails or its answer is rejected. It only rewrites the question for retrieval and writes
 * the answer from what was retrieved; an empty api-key disables it and answers are assembled from the sources.
 */
@ConfigurationProperties(prefix = "ragpos.llm")
public class LlmProperties {

    private String apiKey = "";
    private String baseUrl = "https://api.openai.com";
    private String chatPath = "/v1/chat/completions";
    private String chatModel = "gpt-4o-mini";
    private String gatewayId = "";
    private int maxTokens = 1024;

    public String getGatewayId() {
        return gatewayId;
    }

    public void setGatewayId(String gatewayId) {
        this.gatewayId = gatewayId;
    }

    public int getMaxTokens() {
        return maxTokens;
    }

    public void setMaxTokens(int maxTokens) {
        this.maxTokens = maxTokens;
    }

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

    public String getChatPath() {
        return chatPath;
    }

    public void setChatPath(String chatPath) {
        this.chatPath = chatPath;
    }

    public String getChatModel() {
        return chatModel;
    }

    public void setChatModel(String chatModel) {
        this.chatModel = chatModel;
    }

    /** chat-model split on commas, blanks dropped. */
    public List<String> getChatModels() {
        return Arrays.stream(chatModel == null ? new String[0] : chatModel.split(","))
                .map(String::strip).filter(model -> !model.isEmpty()).toList();
    }
}
