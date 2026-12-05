package com.ragpos.rag_service;

import com.ragpos.rag_service.application.port.out.ChatPort;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Scripted chat model: tests queue the next replies; with nothing queued it answers from the context citing source [1].
 * Also records the last prompt so tests can check what the model was shown.
 */
@TestConfiguration
public class StubChatConfig {

    public static class StubChat implements ChatPort {
        private final Deque<String> replies = new ArrayDeque<>();
        private List<ChatMessage> lastPrompt = List.of();

        public void reply(String json) {
            replies.add(json);
        }

        public List<ChatMessage> lastPrompt() {
            return lastPrompt;
        }

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public String modelName() {
            return "stub-chat";
        }

        @Override
        public String complete(List<ChatMessage> messages) {
            lastPrompt = messages;
            String next = replies.poll();
            return next != null ? next
                    : "{\"status\":\"ANSWERED\",\"answer\":\"Theo quy định được trích dẫn [1].\",\"citations\":[1]}";
        }
    }

    @Bean
    @Primary
    public StubChat stubChat() {
        return new StubChat();
    }
}
