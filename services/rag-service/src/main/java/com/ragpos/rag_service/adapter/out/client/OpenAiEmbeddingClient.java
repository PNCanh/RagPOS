package com.ragpos.rag_service.adapter.out.client;

import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.application.port.out.EmbeddingPort;
import com.ragpos.rag_service.configuration.LlmProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * POST {base-url}{embeddings-path} in the OpenAI shape ({@code {model, input[], dimensions}}), which OpenAI, Gemini's
 * OpenAI-compatible endpoint and most local servers accept. Disabled when no API key is configured.
 */
@Component
public class OpenAiEmbeddingClient implements EmbeddingPort {

    private static final Logger log = LoggerFactory.getLogger(OpenAiEmbeddingClient.class);

    private final LlmProperties properties;
    private final RestClient client;

    public OpenAiEmbeddingClient(LlmProperties properties) {
        this.properties = properties;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        requestFactory.setReadTimeout(Duration.ofSeconds(60));
        this.client = RestClient.builder()
                .requestFactory(requestFactory)
                .baseUrl(properties.getBaseUrl())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getApiKey())
                .build();
    }

    @Override
    public boolean enabled() {
        return properties.isEnabled();
    }

    @Override
    public String modelName() {
        return properties.getEmbeddingModel();
    }

    record EmbeddingItem(int index, float[] embedding) {
    }

    record EmbeddingResponse(List<EmbeddingItem> data) {
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        if (!enabled()) {
            throw new IllegalStateException("Embedding model is not configured");
        }
        Map<String, Object> body = Map.of(
                "model", properties.getEmbeddingModel(),
                "input", texts,
                "dimensions", properties.getEmbeddingDimension());
        EmbeddingResponse response;
        try {
            response = client.post()
                    .uri(properties.getEmbeddingsPath())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(EmbeddingResponse.class);
        } catch (RestClientException e) {
            log.warn("Embedding request failed: {}", e.getMessage());
            throw DomainException.serviceUnavailable("EMBEDDING_UNAVAILABLE", "Dịch vụ embedding không phản hồi.");
        }
        if (response == null || response.data() == null || response.data().size() != texts.size()) {
            throw DomainException.serviceUnavailable("EMBEDDING_UNAVAILABLE", "Dịch vụ embedding trả kết quả không hợp lệ.");
        }
        List<EmbeddingItem> items = new ArrayList<>(response.data());
        items.sort(Comparator.comparingInt(EmbeddingItem::index));
        List<float[]> vectors = new ArrayList<>(items.size());
        for (EmbeddingItem item : items) {
            if (item.embedding() == null || item.embedding().length != properties.getEmbeddingDimension()) {
                throw DomainException.serviceUnavailable("EMBEDDING_DIMENSION_MISMATCH",
                        "Model embedding trả vector không đúng kích thước " + properties.getEmbeddingDimension() + ".");
            }
            vectors.add(item.embedding());
        }
        return vectors;
    }
}
