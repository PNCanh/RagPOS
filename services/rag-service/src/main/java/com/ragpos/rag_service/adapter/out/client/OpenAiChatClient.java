package com.ragpos.rag_service.adapter.out.client;

import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.application.port.out.ChatPort;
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
import java.util.List;
import java.util.Map;

/**
 * POST {base-url}{chat-path} in the OpenAI chat-completions shape with {@code response_format: json_object}, which
 * OpenAI, Gemini's OpenAI-compatible endpoint and most local servers accept.
 */
@Component
public class OpenAiChatClient implements ChatPort {

    private static final Logger log = LoggerFactory.getLogger(OpenAiChatClient.class);

    private final LlmProperties properties;
    private final RestClient client;

    public OpenAiChatClient(LlmProperties properties) {
        this.properties = properties;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        requestFactory.setReadTimeout(Duration.ofSeconds(90));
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
        return properties.getChatModel();
    }

    record Choice(ChatMessage message) {
    }

    record ChatResponse(List<Choice> choices) {
    }

    @Override
    public String complete(List<ChatMessage> messages) {
        if (!enabled()) {
            throw new IllegalStateException("Chat model is not configured");
        }
        Map<String, Object> body = Map.of(
                "model", properties.getChatModel(),
                "messages", messages,
                "temperature", 0.2,
                "response_format", Map.of("type", "json_object"));
        ChatResponse response;
        try {
            response = client.post()
                    .uri(properties.getChatPath())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(ChatResponse.class);
        } catch (RestClientException e) {
            log.warn("Chat request failed: {}", e.getMessage());
            throw DomainException.serviceUnavailable("LLM_UNAVAILABLE", "Mô hình ngôn ngữ không phản hồi.");
        }
        if (response == null || response.choices() == null || response.choices().isEmpty()
                || response.choices().get(0).message() == null || response.choices().get(0).message().content() == null) {
            throw DomainException.serviceUnavailable("LLM_UNAVAILABLE", "Mô hình ngôn ngữ trả kết quả không hợp lệ.");
        }
        return response.choices().get(0).message().content();
    }
}
