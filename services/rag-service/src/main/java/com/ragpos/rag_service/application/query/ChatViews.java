package com.ragpos.rag_service.application.query;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Read models of the law assistant returned by /api/law/conversations. */
public final class ChatViews {

    private ChatViews() {
    }

    /** Fixed note under every answer (SRS 2.2.5.2: answers are business guidance, not legal advice). */
    public static final String DISCLAIMER =
            "Thông tin chỉ mang tính tham khảo, không thay thế tư vấn pháp lý. Trường hợp phức tạp hãy liên hệ cơ quan thuế "
            + "hoặc đơn vị tư vấn có chuyên môn.";

    public record ConversationView(UUID conversationId, String title, String status, int messageCount,
                                   OffsetDateTime createdAt, OffsetDateTime updatedAt) {
    }

    /**
     * A cited article or clause as stored with the answer, re-checked against the graph on read: {@code current} is
     * false when the node has since been removed or its document re-ingested with a new source version.
     */
    public record CitationView(UUID nodeId, UUID documentId, String docNumber, String docTitle, String effectiveStatus,
                               String level, String label, String heading, String path, int sourceVersion, boolean current) {
    }

    /** answerStatus (assistant only): ANSWERED, NO_EVIDENCE or OUT_OF_SCOPE. */
    public record MessageView(UUID messageId, int sequenceNo, String role, String content, List<CitationView> citations,
                              String answerStatus, OffsetDateTime createdAt) {
    }

    public record ConversationDetail(ConversationView conversation, List<MessageView> messages, String disclaimer) {
    }

    /** generator: LLM when the chat model produced the answer, TEMPLATE when it was assembled from the retrieved text. */
    public record AskResult(ConversationView conversation, MessageView question, MessageView answer, String generator,
                            String disclaimer) {
    }
}
