package com.ragpos.rag_service.application.port.out;

import java.util.List;
import java.util.Map;

/**
 * Chat-completion models, tried in the order configured until one gives a usable reply. Disabled when no API key is
 * configured; the assistant then answers from a template.
 */
public interface ChatPort {

    record ChatMessage(String role, String content) {
    }

    boolean enabled();

    /** The configured models, in the order they are tried. */
    List<String> models();

    /**
     * Sends the conversation and returns the model's reply as a JSON object. {@code schema} (a JSON Schema, may be null)
     * constrains the reply where the provider supports it; models follow it far more reliably than a prompt alone.
     */
    String complete(String model, List<ChatMessage> messages, Map<String, Object> schema);
}
