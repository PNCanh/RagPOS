package com.ragpos.rag_service.adapter.out.client;

import com.ragpos.rag_service.configuration.LlmProperties;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OpenAiChatClientTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void reducesAReplyToItsJsonObject() {
        assertThat(OpenAiChatClient.jsonObject(json.readTree("\"{\\\"query\\\":\\\"a\\\"}\""))).isEqualTo("{\"query\":\"a\"}");
        // Some models wrap the object in a code fence or prose, others return it as an object.
        assertThat(OpenAiChatClient.jsonObject(json.readTree("\"```json\\n{\\\"query\\\":\\\"a\\\"}\\n```\""))).isEqualTo("{\"query\":\"a\"}");
        assertThat(OpenAiChatClient.jsonObject(json.readTree("{\"query\":\"a\"}"))).isEqualTo("{\"query\":\"a\"}");
        assertThat(OpenAiChatClient.jsonObject(json.readTree("\"no json\""))).isEqualTo("no json");
    }

    @Test
    void asksForTheSchemaInTheShapeOfTheProvider() {
        Map<String, Object> schema = Map.of("type", "object");
        LlmProperties cloudflare = new LlmProperties();
        cloudflare.setBaseUrl("https://api.cloudflare.com/client/v4/accounts/abc/ai");
        assertThat(new OpenAiChatClient(cloudflare).responseFormat(schema)).isEqualTo(Map.of("type", "json_schema", "json_schema", schema));
        OpenAiChatClient openAi = new OpenAiChatClient(new LlmProperties());
        assertThat(openAi.responseFormat(schema))
                .isEqualTo(Map.of("type", "json_schema", "json_schema", Map.of("name", "reply", "schema", schema, "strict", true)));
        assertThat(openAi.responseFormat(null)).isEqualTo(Map.of("type", "json_object"));
    }

    @Test
    void listsTheModelsToTryInOrder() {
        LlmProperties properties = new LlmProperties();
        properties.setChatModel(" @cf/meta/llama-3.3-70b-instruct-fp8-fast, @cf/zai-org/glm-4.7-flash ,,");
        assertThat(new OpenAiChatClient(properties).models())
                .containsExactly("@cf/meta/llama-3.3-70b-instruct-fp8-fast", "@cf/zai-org/glm-4.7-flash");
    }
}
