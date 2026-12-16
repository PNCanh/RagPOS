package com.ragpos.rag_service.application.port.out;

import java.util.List;

/** A chat-completion model. Disabled when no API key is configured; the assistant then answers from a template. */
public interface ChatPort {

    record ChatMessage(String role, String content) {
    }

    boolean enabled();

    String modelName();

    /** Sends the conversation and returns the model's reply text, which the caller expects to be a JSON object. */
    String complete(List<ChatMessage> messages);
}
