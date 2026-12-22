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
import tools.jackson.databind.JsonNode;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * POST {base-url}{chat-path} in the OpenAI chat-completions shape with a {@code response_format}, which
 * OpenAI, Cloudflare Workers AI and most OpenAI-compatible servers accept. With a gateway id the request carries the
 * {@code cf-aig-gateway-id} header, so Cloudflare routes it through that AI Gateway (caching, logs, rate limits). The
 * reply is reduced to its JSON object: some models wrap it in a code fence or return it as an object. On Workers AI the
 * request turns off the "thinking" of reasoning models (GLM, Gemma...): it costs tens of seconds and, within max_tokens,
 * can leave no room for the answer; the task is reading the sources, not solving a problem.
 */
@Component
public class OpenAiChatClient implements ChatPort {

    private static final Logger log = LoggerFactory.getLogger(OpenAiChatClient.class);

    static final String GATEWAY_HEADER = "cf-aig-gateway-id";

    private final LlmProperties properties;
    private final RestClient client;

    public OpenAiChatClient(LlmProperties properties) {
        this.properties = properties;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        requestFactory.setReadTimeout(Duration.ofSeconds(90));
        RestClient.Builder builder = RestClient.builder()
                .requestFactory(requestFactory)
                .baseUrl(properties.getBaseUrl())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getApiKey());
        if (properties.getGatewayId() != null && !properties.getGatewayId().isBlank()) {
            builder.defaultHeader(GATEWAY_HEADER, properties.getGatewayId().strip());
        }
        this.client = builder.build();
    }

    @Override
    public boolean enabled() {
        return properties.isEnabled();
    }

    @Override
    public List<String> models() {
        return properties.getChatModels();
    }

    record Message(String role, JsonNode content) {
    }

    record Choice(Message message) {
    }

    record ChatResponse(List<Choice> choices) {
    }

    @Override
    public String complete(String model, List<ChatMessage> messages, Map<String, Object> schema) {
        if (!enabled()) {
            throw new IllegalStateException("Chat model is not configured");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("temperature", 0.2);
        body.put("max_tokens", properties.getMaxTokens());
        body.put("response_format", responseFormat(schema));
        if (cloudflare()) body.put("chat_template_kwargs", Map.of("enable_thinking", false));
        ChatResponse response;
        try {
            response = Retry.onTransientErrors(() -> client.post()
                    .uri(properties.getChatPath())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(ChatResponse.class));
        } catch (RestClientException e) {
            log.warn("Chat request to {} failed: {}", model, e.getMessage());
            throw DomainException.serviceUnavailable("LLM_UNAVAILABLE", "Mô hình ngôn ngữ không phản hồi.");
        }
        if (response == null || response.choices() == null || response.choices().isEmpty()
                || response.choices().get(0).message() == null || response.choices().get(0).message().content() == null
                || response.choices().get(0).message().content().isNull()) {
            throw DomainException.serviceUnavailable("LLM_UNAVAILABLE", "Mô hình ngôn ngữ trả kết quả không hợp lệ.");
        }
        return jsonObject(response.choices().get(0).message().content());
    }

    /**
     * json_object without a schema. With one, the json_schema shape of the provider: Workers AI takes the schema itself,
     * OpenAI wraps it as {name, schema, strict}.
     */
    Map<String, Object> responseFormat(Map<String, Object> schema) {
        if (schema == null) return Map.of("type", "json_object");
        if (cloudflare()) return Map.of("type", "json_schema", "json_schema", schema);
        return Map.of("type", "json_schema", "json_schema", Map.of("name", "reply", "schema", schema, "strict", true));
    }

    private boolean cloudflare() {
        return properties.getBaseUrl().contains("cloudflare.com");
    }

    /** The JSON object of a reply: as is when the model returned an object, else the text from the first '{' to the last '}'. */
    static String jsonObject(JsonNode content) {
        if (content.isObject()) return content.toString();
        String text = content.asString("");
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        return start >= 0 && end > start ? text.substring(start, end + 1) : text;
    }
}
