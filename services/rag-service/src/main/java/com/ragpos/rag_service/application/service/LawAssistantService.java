package com.ragpos.rag_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.adapter.out.persistence.ConversationRepository;
import com.ragpos.rag_service.adapter.out.persistence.ConversationRepository.MessageRow;
import com.ragpos.rag_service.adapter.out.persistence.LegalGraphRepository;
import com.ragpos.rag_service.adapter.out.persistence.LegalGraphRepository.Filters;
import com.ragpos.rag_service.adapter.out.persistence.LegalGraphRepository.RefRow;
import com.ragpos.rag_service.application.port.out.ChatPort;
import com.ragpos.rag_service.application.port.out.ChatPort.ChatMessage;
import com.ragpos.rag_service.application.query.ChatViews;
import com.ragpos.rag_service.application.query.ChatViews.AskResult;
import com.ragpos.rag_service.application.query.ChatViews.CitationView;
import com.ragpos.rag_service.application.query.ChatViews.ConversationDetail;
import com.ragpos.rag_service.application.query.ChatViews.ConversationView;
import com.ragpos.rag_service.application.query.ChatViews.MessageView;
import com.ragpos.rag_service.application.query.LawViews.NodeRef;
import com.ragpos.rag_service.application.query.LawViews.RelationView;
import com.ragpos.rag_service.application.query.LawViews.SearchHit;
import com.ragpos.rag_service.domain.model.VietnameseText;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SRS 2.2.5.2 "Hỏi đáp về luật": Graph-RAG over the legal graph with hallucination control.
 * <ol>
 * <li>Retrieve: hybrid search (relaxed full text + vector), then follow {@code legal_relations} from the hits so a
 * guiding Thông tư or an amending Nghị định is in the context too.</li>
 * <li>Classify: no business-law vocabulary in the question → OUT_OF_SCOPE before anything is retrieved (a weather
 * question must not be answered from an article that happens to share a word); nothing retrieved → NO_EVIDENCE.</li>
 * <li>Answer: the chat model gets only the retrieved text and must return JSON {@code {status, answer, citations}}
 * where citations are indexes into that context; unknown indexes are dropped. Without a model, or when it fails or
 * cites nothing, the answer is assembled from the retrieved text itself.</li>
 * <li>Store question and answer (citations with node id and source version) in the user's conversation.</li>
 * </ol>
 */
@Service
public class LawAssistantService {

    private static final Logger log = LoggerFactory.getLogger(LawAssistantService.class);

    static final String NO_EVIDENCE_ANSWER =
            "Kho văn bản hiện có chưa có quy định phù hợp để trả lời câu hỏi này. Bạn có thể diễn đạt lại câu hỏi, "
            + "tra cứu trực tiếp trong thẻ \"Tra cứu văn bản\" hoặc liên hệ cơ quan thuế để được hướng dẫn.";
    static final String OUT_OF_SCOPE_ANSWER =
            "Trợ lý chỉ hỗ trợ các quy định pháp luật dành cho hộ kinh doanh (thuế, đăng ký kinh doanh, hóa đơn, kế toán, "
            + "lao động). Câu hỏi này nằm ngoài phạm vi đó nên chưa có thông tin để trả lời.";

    private static final int TOP_K = 6;
    private static final int CANDIDATES = 18;
    private static final int RELATED_LIMIT = 4;
    private static final int HISTORY_MESSAGES = 6;
    private static final int MAX_QUESTION_LENGTH = 2000;
    private static final int CONTEXT_CHARS = 1500;
    private static final int TITLE_LENGTH = 80;
    private static final Pattern NUMBER = Pattern.compile("\\d+");

    /** Folded (accent-free) vocabulary of household-business law; a question with none of these is out of scope. Generous on purpose. */
    private static final List<String> SCOPE_KEYWORDS = List.of(
            "thue", "hoa don", "kinh doanh", "ho kd", "le phi", "mon bai", "ke khai", "nop", "lao dong", "luong", "hop dong",
            "ke toan", "dang ky", "giay phep", "giay chung nhan", "doanh thu", "gtgt", "gia tri gia tang", "tncn", "thu nhap",
            "phat", "luat", "nghi dinh", "thong tu", "nghi quyet", "dieu ", "khoan", "quy dinh", "co quan", "ma so", "chung tu",
            "so sach", "ban hang", "cua hang", "quan ", "nhan vien", "nguoi lao dong", "bao hiem", "may tinh tien", "dien tu",
            "nganh nghe", "tam ngung", "cham dut", "giai the", "tru so", "dia diem", "kiem tra", "thanh tra", "mien", "giam",
            "uu dai", "ho so", "thu tuc", "chi nhanh", "buon ban", "von", "khach hang", "nguoi mua", "nguoi ban", "hang hoa",
            "dich vu", "muc", "ty le", "han ", "thoi han", "cach tinh", "chiu", "giay to", "quy trinh", "bat buoc", "nghia vu",
            "trach nhiem", "quyen", "cho thue", "mat bang", "bien hieu", "an toan", "ve sinh", "to khai", "khai", "tien", "chi phi",
            "nhan cong", "nha nuoc", "phap luat", "phap ly", "duoc phep", "cam", "vi pham", "xu ly", "bao cao", "so sach",
            "thanh toan", "chuyen khoan", "tai khoan", "ngan hang", "cua hang", "quan an", "tap hoa", "online", "san thuong mai");

    private static final String SYSTEM_PROMPT = """
            Bạn là trợ lý tra cứu pháp luật cho hộ kinh doanh tại Việt Nam trong hệ thống RagPOS.
            Chỉ được trả lời dựa trên các đoạn văn bản pháp luật trong phần NGỮ CẢNH; tuyệt đối không bịa, không suy diễn \
            ngoài nội dung đó và không dùng kiến thức bên ngoài.
            Trả lời ngắn gọn, đi thẳng vào vấn đề, bằng tiếng Việt, có thể dùng gạch đầu dòng. Ghi rõ nếu một quy định \
            đã hết hiệu lực hoặc bị sửa đổi theo trạng thái trong ngữ cảnh. Sau mỗi ý, chèn chỉ số nguồn dạng [1], [2].
            Luôn trả về đúng một đối tượng JSON với các trường:
            - "status": "ANSWERED" nếu ngữ cảnh đủ để trả lời; "NO_EVIDENCE" nếu câu hỏi thuộc pháp luật kinh doanh nhưng \
            ngữ cảnh không chứa quy định phù hợp; "OUT_OF_SCOPE" nếu câu hỏi không liên quan đến pháp luật dành cho hộ kinh doanh.
            - "answer": câu trả lời (để trống khi status khác ANSWERED).
            - "citations": mảng các chỉ số nguồn (số nguyên) đã dùng trong câu trả lời.
            """;

    private final LawSearchService search;
    private final LegalGraphRepository graph;
    private final ConversationRepository conversations;
    private final ChatPort chat;
    private final ObjectMapper json;

    public LawAssistantService(LawSearchService search, LegalGraphRepository graph, ConversationRepository conversations,
                               ChatPort chat, ObjectMapper json) {
        this.search = search;
        this.graph = graph;
        this.conversations = conversations;
        this.chat = chat;
        this.json = json;
    }

    // ---- conversations ---------------------------------------------------------------------------------------------

    public List<ConversationView> list(UUID tenantId, UUID userId) {
        return conversations.list(tenantId, userId);
    }

    public ConversationView create(UUID tenantId, UUID userId) {
        return conversations.create(tenantId, userId);
    }

    public ConversationDetail detail(UUID tenantId, UUID userId, UUID conversationId) {
        ConversationView conversation = require(tenantId, userId, conversationId);
        List<MessageRow> rows = conversations.messages(tenantId, conversationId);
        return new ConversationDetail(conversation, toViews(rows), ChatViews.DISCLAIMER);
    }

    private ConversationView require(UUID tenantId, UUID userId, UUID conversationId) {
        return conversations.find(tenantId, userId, conversationId)
                .orElseThrow(() -> DomainException.notFound("CONVERSATION_NOT_FOUND", "Không tìm thấy cuộc trò chuyện."));
    }

    // ---- ask -------------------------------------------------------------------------------------------------------

    /** One retrieved passage offered to the model; {@code via} says how a relation-expanded passage got in. */
    record ContextItem(int index, RefRow row, String via) {
    }

    record Draft(String status, String answer, List<ContextItem> citations, String generator) {
    }

    @Transactional
    public AskResult ask(UUID tenantId, UUID userId, UUID conversationId, String content) {
        if (content == null || content.isBlank()) {
            throw DomainException.badRequest("QUESTION_REQUIRED", "Nhập câu hỏi trước khi gửi.");
        }
        String question = content.trim();
        if (question.length() > MAX_QUESTION_LENGTH) {
            throw DomainException.badRequest("QUESTION_TOO_LONG", "Câu hỏi tối đa " + MAX_QUESTION_LENGTH + " ký tự.");
        }
        require(tenantId, userId, conversationId);
        conversations.lock(tenantId, conversationId);
        List<MessageRow> history = conversations.messages(tenantId, conversationId);

        Draft draft = inScope(question)
                ? answer(question, history, retrieve(question, history))
                : new Draft("OUT_OF_SCOPE", OUT_OF_SCOPE_ANSWER, List.of(), "TEMPLATE");

        int sequence = conversations.nextSequence(tenantId, conversationId);
        MessageRow asked = conversations.insertMessage(tenantId, conversationId, sequence, "USER", question, null, null);
        MessageRow answered = conversations.insertMessage(tenantId, conversationId, sequence + 1, "ASSISTANT", draft.answer(),
                citationsJson(draft.citations()), draft.status());
        conversations.touch(tenantId, conversationId, title(question));

        ConversationView conversation = require(tenantId, userId, conversationId);
        List<MessageView> views = toViews(List.of(asked, answered));
        return new AskResult(conversation, views.get(0), views.get(1), draft.generator(), ChatViews.DISCLAIMER);
    }

    private List<ContextItem> retrieve(String question, List<MessageRow> history) {
        List<SearchHit> hits = search.search(question, Filters.NONE, CANDIDATES, true).hits();
        if (hits.isEmpty()) {
            // A follow-up ("còn mức phạt thì sao?") carries little on its own: retry with the previous question.
            String previous = history.reversed().stream().filter(m -> "USER".equals(m.role())).map(MessageRow::content)
                    .findFirst().orElse(null);
            if (previous != null) {
                hits = search.search(previous + " " + question, Filters.NONE, CANDIDATES, true).hits();
            }
        }
        if (hits.isEmpty()) return List.of();
        // Rules in force come first (an expired decree with many matching clauses must not crowd out its replacement);
        // expired ones stay in the context so the model can say what changed.
        hits = hits.stream().sorted(Comparator.comparing((SearchHit h) -> "HET_HIEU_LUC".equals(h.node().effectiveStatus())))
                .limit(TOP_K).toList();

        Set<UUID> ids = new LinkedHashSet<>();
        Map<UUID, String> via = new LinkedHashMap<>();
        for (SearchHit hit : hits) ids.add(hit.node().nodeId());

        // Graph step: pull in what guides, amends, replaces or refers to the hits (and what they point to).
        int related = 0;
        for (RelationView relation : graph.relationsOfNodes(new ArrayList<>(ids))) {
            if (related >= RELATED_LIMIT) break;
            boolean fromHit = ids.contains(relation.from().nodeId());
            NodeRef other = fromHit ? relation.to() : relation.from();
            NodeRef hit = fromHit ? relation.from() : relation.to();
            if (ids.contains(other.nodeId()) || via.containsKey(other.nodeId())) continue;
            via.put(other.nodeId(), describe(relation.relationType(), fromHit, hit));
            related++;
        }

        List<UUID> all = new ArrayList<>(ids);
        all.addAll(via.keySet());
        Map<UUID, RefRow> rows = graph.refs(all);
        List<ContextItem> context = new ArrayList<>();
        for (UUID id : all) {
            RefRow row = rows.get(id);
            if (row == null || row.content() == null) continue;
            context.add(new ContextItem(context.size() + 1, row, via.get(id)));
        }
        return context;
    }

    private static String describe(String type, boolean fromHit, NodeRef hit) {
        String target = hit.docNumber() + " " + hit.label();
        return switch (type) {
            case "GUIDES" -> fromHit ? "được hướng dẫn chi tiết tại đây, dẫn từ " + target : "hướng dẫn cho " + target;
            case "AMENDS" -> fromHit ? "sửa đổi, bổ sung bởi " + target : "sửa đổi, bổ sung " + target;
            case "REPLACES" -> fromHit ? "thay thế bởi " + target : "thay thế " + target;
            default -> fromHit ? "được dẫn chiếu từ " + target : "dẫn chiếu tới " + target;
        };
    }

    private Draft answer(String question, List<MessageRow> history, List<ContextItem> context) {
        if (context.isEmpty()) {
            return new Draft("NO_EVIDENCE", NO_EVIDENCE_ANSWER, List.of(), "TEMPLATE");
        }
        if (chat.enabled()) {
            try {
                Draft draft = parse(chat.complete(prompt(question, history, context)), context);
                if (draft != null) return draft;
                log.warn("Chat model answered without usable citations; falling back to the template answer");
            } catch (DomainException | JacksonException e) {
                log.warn("Chat model unavailable, falling back to the template answer: {}", e.getMessage());
            }
        }
        return template(context);
    }

    private static boolean inScope(String question) {
        String folded = " " + VietnameseText.fold(question) + " ";
        return SCOPE_KEYWORDS.stream().anyMatch(folded::contains);
    }

    private List<ChatMessage> prompt(String question, List<MessageRow> history, List<ContextItem> context) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatMessage("system", SYSTEM_PROMPT));
        int from = Math.max(0, history.size() - HISTORY_MESSAGES);
        for (MessageRow row : history.subList(from, history.size())) {
            messages.add(new ChatMessage("USER".equals(row.role()) ? "user" : "assistant", row.content()));
        }
        StringBuilder user = new StringBuilder("NGỮ CẢNH:\n");
        for (ContextItem item : context) {
            NodeRef ref = item.row().ref();
            user.append('[').append(item.index()).append("] ").append(ref.docNumber()).append(" – ").append(ref.docTitle())
                    .append(" (").append(statusLabel(ref.effectiveStatus())).append(") – ").append(ref.path());
            if (ref.heading() != null) user.append(": ").append(ref.heading());
            if (item.via() != null) user.append(" [").append(item.via()).append(']');
            user.append('\n').append(clip(item.row().content(), CONTEXT_CHARS)).append("\n\n");
        }
        user.append("CÂU HỎI: ").append(question);
        messages.add(new ChatMessage("user", user.toString()));
        return messages;
    }

    /** Null when the model's JSON is unusable (so the caller falls back); unknown citation indexes are dropped. */
    private Draft parse(String reply, List<ContextItem> context) {
        JsonNode node = json.readTree(reply);
        String status = node.path("status").asString("").trim().toUpperCase();
        if ("NO_EVIDENCE".equals(status)) return new Draft(status, NO_EVIDENCE_ANSWER, List.of(), "LLM");
        if ("OUT_OF_SCOPE".equals(status)) return new Draft(status, OUT_OF_SCOPE_ANSWER, List.of(), "LLM");
        String answer = node.path("answer").asString("").trim();
        if (answer.isEmpty()) return null;
        List<ContextItem> cited = new ArrayList<>();
        for (JsonNode c : node.path("citations")) {
            Matcher m = NUMBER.matcher(c.asString(""));
            if (!m.find()) continue;
            int index = Integer.parseInt(m.group());
            context.stream().filter(item -> item.index() == index && !cited.contains(item)).findFirst().ifPresent(cited::add);
        }
        return cited.isEmpty() ? null : new Draft("ANSWERED", answer, cited, "LLM");
    }

    /** No model: quote the most relevant passages verbatim, each attributed, so the answer is grounded by construction. */
    private static Draft template(List<ContextItem> context) {
        StringBuilder text = new StringBuilder("Theo kho văn bản hiện có, các quy định liên quan nhất:\n");
        List<ContextItem> cited = new ArrayList<>();
        for (ContextItem item : context) {
            if (cited.size() == 3) break;
            if (item.via() != null) continue;
            NodeRef ref = item.row().ref();
            text.append("\n• ").append(ref.docNumber()).append(", ").append(ref.path());
            if (ref.heading() != null) text.append(" (").append(ref.heading()).append(')');
            if (!"CON_HIEU_LUC".equals(ref.effectiveStatus())) text.append(" – ").append(statusLabel(ref.effectiveStatus()));
            text.append(": ").append(clip(item.row().content(), 400)).append(" [").append(cited.size() + 1).append(']');
            cited.add(item);
        }
        return new Draft("ANSWERED", text.toString(), cited, "TEMPLATE");
    }

    // ---- citations -------------------------------------------------------------------------------------------------

    private String citationsJson(List<ContextItem> cited) {
        List<Map<String, Object>> stored = new ArrayList<>();
        for (ContextItem item : cited) {
            NodeRef ref = item.row().ref();
            stored.add(Map.of("nodeId", ref.nodeId().toString(), "documentId", ref.documentId().toString(),
                    "sourceVersion", ref.sourceVersion(), "docNumber", ref.docNumber(), "label", ref.label(), "path", ref.path()));
        }
        return json.writeValueAsString(stored);
    }

    /** Stored citations are re-read against the graph: a re-ingested or removed node is shown as no longer current. */
    private List<MessageView> toViews(List<MessageRow> rows) {
        Map<UUID, List<JsonNode>> stored = new LinkedHashMap<>();
        for (MessageRow row : rows) {
            if (row.citationsJson() == null) continue;
            for (JsonNode c : json.readTree(row.citationsJson())) {
                stored.computeIfAbsent(UUID.fromString(c.path("nodeId").asString()), k -> new ArrayList<>()).add(c);
            }
        }
        Map<UUID, RefRow> current = graph.refs(stored.keySet());
        List<MessageView> views = new ArrayList<>();
        for (MessageRow row : rows) {
            List<CitationView> citations = new ArrayList<>();
            if (row.citationsJson() != null) {
                for (JsonNode c : json.readTree(row.citationsJson())) {
                    UUID nodeId = UUID.fromString(c.path("nodeId").asString());
                    int version = c.path("sourceVersion").asInt();
                    RefRow live = current.get(nodeId);
                    if (live == null) {
                        citations.add(new CitationView(nodeId, UUID.fromString(c.path("documentId").asString()),
                                c.path("docNumber").asString(), null, null, null, c.path("label").asString(), null,
                                c.path("path").asString(), version, false));
                    } else {
                        NodeRef ref = live.ref();
                        citations.add(new CitationView(ref.nodeId(), ref.documentId(), ref.docNumber(), ref.docTitle(),
                                ref.effectiveStatus(), ref.level(), ref.label(), ref.heading(), ref.path(), ref.sourceVersion(),
                                ref.sourceVersion() == version));
                    }
                }
            }
            views.add(new MessageView(row.messageId(), row.sequenceNo(), row.role(), row.content(), citations, row.answerStatus(),
                    row.createdAt()));
        }
        return views;
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private static String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "CON_HIEU_LUC" -> "còn hiệu lực";
            case "SUA_DOI_BO_SUNG" -> "đã sửa đổi, bổ sung";
            case "HET_HIEU_LUC" -> "hết hiệu lực";
            default -> status;
        };
    }

    private static String clip(String content, int max) {
        String flat = content.replaceAll("\\s+", " ").trim();
        return flat.length() <= max ? flat : flat.substring(0, max).trim() + "…";
    }

    private static String title(String question) {
        return question.length() <= TITLE_LENGTH ? question : question.substring(0, TITLE_LENGTH).trim() + "…";
    }
}
