package com.ragpos.rag_service.application.query;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Read models of the assistant returned by /api/law/conversations. */
public final class ChatViews {

    private ChatViews() {
    }

    /** Fixed note under every answer (SRS 2.2.5.2: answers are business guidance, not legal advice). */
    public static final String DISCLAIMER =
            "Số liệu bán hàng được lấy từ hệ thống tại thời điểm trả lời. Thông tin pháp luật chỉ mang tính tham khảo, không "
            + "thay thế tư vấn pháp lý; trường hợp phức tạp hãy liên hệ cơ quan thuế hoặc đơn vị tư vấn có chuyên môn.";

    public record ConversationView(UUID conversationId, String title, String status, int messageCount,
                                   OffsetDateTime createdAt, OffsetDateTime updatedAt) {
    }

    /**
     * A cited source as stored with the answer. {@code kind}:
     * <ul>
     * <li>DOCUMENT: a passage of an uploaded file; {@code category} LAW (văn bản pháp luật) or STORE (tài liệu cửa hàng),
     * chunkId the passage, documentId the file, title its name and location where in the file; {@code current} is false
     * once the file was deleted.</li>
     * <li>DATA: sales figures read when the question was asked; title names them ("Doanh thu 22/12/2026").</li>
     * <li>LAW: a citation of the former built-in legal library, kept in old conversations; never current.</li>
     * </ul>
     */
    public record CitationView(String kind, String category, UUID chunkId, UUID documentId, String title, String location,
                               boolean current) {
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
