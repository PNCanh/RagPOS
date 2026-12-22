package com.ragpos.rag_service;

import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.application.port.out.ChatPort;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * Scripted chat model with two queues, one per call the assistant makes:
 * <ul>
 * <li>rewriting the question (system prompt "Bạn giúp hệ thống tìm kiếm..."): {@link #rewrite(String)}; with nothing
 * queued it returns the question unchanged;</li>
 * <li>answering: {@link #reply(String)}; with nothing queued it answers citing source [1].</li>
 * </ul>
 * Setting {@link #enabled} to false makes the assistant run without a model; {@link #models(String...)} sets the models
 * tried in turn, and a queued {@link #FAIL} makes that call fail as an unreachable model would. Records the last prompt
 * of each kind and the model of every answering call.
 */
@TestConfiguration
public class StubChatConfig {

    public static class StubChat implements ChatPort {
        public static final String FAIL = "FAIL";

        private List<String> models = List.of("stub-chat");
        public final List<String> answeringModels = new ArrayList<>();
        private final Deque<String> rewrites = new ArrayDeque<>();
        private final Deque<String> replies = new ArrayDeque<>();
        private List<ChatMessage> lastPrompt = List.of();
        private List<ChatMessage> lastRewritePrompt = List.of();
        private boolean enabled = true;

        public void rewrite(String json) {
            rewrites.add(json);
        }

        public void reply(String json) {
            replies.add(json);
        }

        public void enabled(boolean enabled) {
            this.enabled = enabled;
        }

        public void models(String... models) {
            this.models = List.of(models);
        }

        /** The last answering prompt. */
        public List<ChatMessage> lastPrompt() {
            return lastPrompt;
        }

        public List<ChatMessage> lastRewritePrompt() {
            return lastRewritePrompt;
        }

        public void reset() {
            rewrites.clear();
            replies.clear();
            lastPrompt = List.of();
            lastRewritePrompt = List.of();
            enabled = true;
            models = List.of("stub-chat");
            answeringModels.clear();
        }

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public List<String> models() {
            return models;
        }

        @Override
        public String complete(String model, List<ChatMessage> messages, Map<String, Object> schema) {
            if (messages.get(0).content().startsWith("Bạn giúp hệ thống tìm kiếm")) {
                lastRewritePrompt = messages;
                String next = rewrites.poll();
                if (next != null) return next;
                String question = messages.get(messages.size() - 1).content().replaceFirst("(?s)^.*CÂU HỎI: ", "")
                        .replace("\\", "\\\\").replace("\"", "\\\"");
                return "{\"query\":\"" + question + "\"}";
            }
            lastPrompt = messages;
            answeringModels.add(model);
            String next = replies.poll();
            if (FAIL.equals(next)) throw DomainException.serviceUnavailable("LLM_UNAVAILABLE", "stub failure");
            return next != null ? next
                    : "{\"status\":\"ANSWERED\",\"answer\":\"Theo nguồn được trích dẫn [1].\",\"citations\":[1]}";
        }
    }

    @Bean
    @Primary
    public StubChat stubChat() {
        return new StubChat();
    }
}
