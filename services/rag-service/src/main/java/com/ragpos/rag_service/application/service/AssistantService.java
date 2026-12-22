package com.ragpos.rag_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.adapter.out.persistence.ConversationRepository;
import com.ragpos.rag_service.adapter.out.persistence.ConversationRepository.MessageRow;
import com.ragpos.rag_service.adapter.out.persistence.StoreDocumentRepository;
import com.ragpos.rag_service.adapter.out.persistence.StoreDocumentRepository.ChunkRow;
import com.ragpos.rag_service.application.port.out.BusinessDataPort.Caller;
import com.ragpos.rag_service.application.port.out.ChatPort;
import com.ragpos.rag_service.application.port.out.ChatPort.ChatMessage;
import com.ragpos.rag_service.application.query.ChatViews;
import com.ragpos.rag_service.application.query.ChatViews.AskResult;
import com.ragpos.rag_service.application.query.ChatViews.CitationView;
import com.ragpos.rag_service.application.query.ChatViews.ConversationDetail;
import com.ragpos.rag_service.application.query.ChatViews.ConversationView;
import com.ragpos.rag_service.application.query.ChatViews.MessageView;
import com.ragpos.rag_service.application.service.QuestionRouter.Action;
import com.ragpos.rag_service.application.service.QuestionRouter.Route;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The RagPOS assistant. Retrieval is decided by code; the language model (optional, OpenAI-compatible) only rewrites
 * the question for retrieval and words the answer from what was retrieved.
 * <ol>
 * <li>Rewrite (model): the question and recent history become one standalone question ("còn hôm qua?" after a revenue
 * question → "Doanh thu hôm qua là bao nhiêu?"). Without a model the question is used as asked.</li>
 * <li>Route (code, {@link QuestionRouter}): sales tools with their dates and product, or a search of the uploaded
 * documents (legal ones first for a legal question).</li>
 * <li>Gather: numbered sources; figures come from the sales services with the asker's own credentials, passages from
 * the household's uploaded files (legal documents for everyone, store documents for knowledge.manage).</li>
 * <li>Answer (model): JSON {@code {status, answer, citations}} from those sources only; unknown citation indexes are
 * dropped, and an answer citing nothing or stating a number absent from the sources is replaced by the sources
 * themselves, attributed. Without a model, that is always the answer.</li>
 * </ol>
 */
@Service
public class AssistantService {

    private static final Logger log = LoggerFactory.getLogger(AssistantService.class);

    static final String NO_EVIDENCE_ANSWER =
            "Chưa tìm thấy dữ liệu hoặc tài liệu phù hợp để trả lời câu hỏi này. Bạn có thể diễn đạt lại câu hỏi (nêu rõ ngày, "
            + "sản phẩm hoặc nội dung cần tìm), hoặc nhờ chủ cửa hàng tải tài liệu liên quan lên mục \"Tài liệu\".";
    static final String OUT_OF_SCOPE_ANSWER =
            "Trợ lý chỉ hỗ trợ các câu hỏi về hoạt động của cửa hàng (doanh thu, đơn hàng, tồn kho), tài liệu của cửa hàng và "
            + "văn bản pháp luật đã được tải lên. Câu hỏi này nằm ngoài phạm vi đó nên chưa có thông tin để trả lời.";

    private static final int MAIN_PASSAGES = 4;
    private static final int OTHER_PASSAGES = 2;
    private static final int MAX_SOURCES = 12;
    private static final int HISTORY_MESSAGES = 6;
    private static final int MAX_QUESTION_LENGTH = 2000;
    private static final int CONTEXT_CHARS = 1500;
    /** Data sources are already the answer's material (lists of staff, products, orders): shown almost whole. */
    private static final int DATA_CONTEXT_CHARS = 6000;
    private static final int TITLE_LENGTH = 80;
    private static final Pattern NUMBER = Pattern.compile("\\d+");
    private static final Pattern CITATION_MARK = Pattern.compile("\\[\\d+]");
    private static final Pattern FIGURE = Pattern.compile("\\d[\\d.,]*");
    /** A list line of an answer and the name it starts with, up to "(", ":", ",", "–" or " - ". */
    private static final Pattern LIST_ITEM = Pattern.compile("(?m)^[ \\t]*[-•*][ \\t]*([^(:,–\\n]+?)(?=[ \\t]+-[ \\t]|[ \\t]*[(:,–]|[ \\t]*$)");
    /** Letters only Vietnamese uses; an answer without any of them is in another language. */
    private static final Pattern VIETNAMESE = Pattern.compile("[ăâđêôơưĂÂĐÊÔƠƯàáảãạằắẳẵặầấẩẫậèéẻẽẹềếểễệìíỉĩịòóỏõọồốổỗộờớởỡợùúủũụừứửữựỳýỷỹỵ]");

    private static final Map<String, Object> REWRITE_SCHEMA = Map.of("type", "object", "additionalProperties", false,
            "required", List.of("query"), "properties", Map.of("query", Map.of("type", "string")));
    private static final Map<String, Object> ANSWER_SCHEMA = Map.of("type", "object", "additionalProperties", false,
            "required", List.of("status", "answer", "citations"), "properties", Map.of(
                    "status", Map.of("type", "string", "enum", List.of("ANSWERED", "NO_EVIDENCE", "OUT_OF_SCOPE")),
                    "answer", Map.of("type", "string"),
                    "citations", Map.of("type", "array", "items", Map.of("type", "integer"))));
    private static final DateTimeFormatter TODAY = DateTimeFormatter.ofPattern("EEEE, 'ngày' dd/MM/yyyy", Locale.of("vi", "VN"));

    private static final String REWRITE_PROMPT = """
            Bạn giúp hệ thống tìm kiếm của trợ lý RagPOS (hộ kinh doanh). Viết lại câu hỏi cuối cùng của người dùng thành MỘT \
            câu hỏi tiếng Việt độc lập, đầy đủ ý, dựa vào lịch sử hội thoại khi đó là câu hỏi tiếp nối. Ví dụ: sau câu hỏi về \
            doanh thu, "còn hôm qua?" thành "Doanh thu hôm qua là bao nhiêu?".
            Giữ nguyên ngày tháng, cách nói thời gian (hôm nay, tháng trước...), con số, tên và mã sản phẩm, tên tài liệu như \
            người dùng viết. Không thêm thông tin mới, không trả lời câu hỏi.
            Chỉ trả về một đối tượng JSON: {"query": "..."}
            """;

    private static final String ANSWER_PROMPT = """
            Bạn là trợ lý RagPOS của một hộ kinh doanh tại Việt Nam. Nhiệm vụ duy nhất của bạn là viết câu trả lời dễ đọc \
            từ các nguồn trong phần NGỮ CẢNH: dữ liệu lấy trực tiếp từ hệ thống của cửa hàng (doanh thu, đơn hàng, tồn kho, \
            sản phẩm, tài khoản nhân sự) và các tài liệu chủ hộ đã tải lên.
            Quy tắc:
            - Luôn viết bằng tiếng Việt, câu hoàn chỉnh, không chen từ tiếng Anh (viết "Có", không viết "Yes"). Câu đầu tiên trả lời thẳng vào điều được hỏi (con số, tên, có/không) \
            kèm chủ ngữ, ví dụ "Cửa hàng có 4 tài khoản nhân sự." chứ không chỉ "4" hay "Có". Sau đó chỉ thêm chi tiết thật \
            sự cần thiết; khi người dùng hỏi danh sách hoặc hỏi "có ... nào không" thì liệt kê ngắn gọn bằng gạch đầu dòng \
            (tối đa 10 mục, nói rõ còn bao nhiêu mục khác).
            - Chỉ dùng thông tin trong NGỮ CẢNH. Không bịa, không dùng kiến thức bên ngoài, không tự cộng, trừ, làm tròn hay \
            ước lượng số liệu: chép đúng con số như trong nguồn và nêu rõ ngày hoặc khoảng thời gian của số liệu.
            - Bỏ qua nguồn không liên quan đến câu hỏi. Nếu nguồn cho biết không lấy được dữ liệu (ví dụ không có quyền) thì \
            nói rõ điều đó.
            - Không chèn ký hiệu trích dẫn như [1] vào câu trả lời; ghi chỉ số các nguồn đã dùng vào trường "citations".
            Luôn trả về đúng một đối tượng JSON:
            - "status": "ANSWERED" nếu ngữ cảnh đủ để trả lời; "NO_EVIDENCE" nếu ngữ cảnh không chứa thông tin phù hợp; \
            "OUT_OF_SCOPE" nếu câu hỏi không liên quan đến cửa hàng, việc kinh doanh hay pháp luật cho hộ kinh doanh.
            - "answer": câu trả lời bằng tiếng Việt (để trống khi status khác ANSWERED).
            - "citations": mảng chỉ số (số nguyên) của những nguồn thực sự dùng để trả lời, thường chỉ một hoặc hai nguồn.
            """;


    /** Who asks: tenant and user, whether they may search the store documents, and their credentials for the sales services. */
    public record Asker(UUID tenantId, UUID userId, boolean canUseStoreDocuments, Caller caller) {
    }

    record ContextItem(int index, ContextSource source) {
    }

    record Draft(String status, String answer, List<ContextItem> citations, String generator) {
    }

    private final QuestionRouter router;
    private final StoreDocumentService documents;
    private final StoreDocumentRepository storeDocuments;
    private final BusinessDataTools tools;
    private final ConversationRepository conversations;
    private final ChatPort chat;
    private final ObjectMapper json;
    private final Clock clock;

    public AssistantService(QuestionRouter router, StoreDocumentService documents, StoreDocumentRepository storeDocuments,
                            BusinessDataTools tools, ConversationRepository conversations, ChatPort chat, ObjectMapper json,
                            Clock clock) {
        this.clock = clock;
        this.router = router;
        this.documents = documents;
        this.storeDocuments = storeDocuments;
        this.tools = tools;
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
        return new ConversationDetail(conversation, toViews(tenantId, rows), ChatViews.DISCLAIMER);
    }

    private ConversationView require(UUID tenantId, UUID userId, UUID conversationId) {
        return conversations.find(tenantId, userId, conversationId)
                .orElseThrow(() -> DomainException.notFound("CONVERSATION_NOT_FOUND", "Không tìm thấy cuộc trò chuyện."));
    }

    // ---- ask -------------------------------------------------------------------------------------------------------

    @Transactional
    public AskResult ask(Asker asker, UUID conversationId, String content) {
        if (content == null || content.isBlank()) {
            throw DomainException.badRequest("QUESTION_REQUIRED", "Nhập câu hỏi trước khi gửi.");
        }
        String question = content.trim();
        if (question.length() > MAX_QUESTION_LENGTH) {
            throw DomainException.badRequest("QUESTION_TOO_LONG", "Câu hỏi tối đa " + MAX_QUESTION_LENGTH + " ký tự.");
        }
        UUID tenantId = asker.tenantId();
        require(tenantId, asker.userId(), conversationId);
        conversations.lock(tenantId, conversationId);
        List<MessageRow> history = conversations.messages(tenantId, conversationId);
        List<String> asked = history.reversed().stream().filter(m -> "USER".equals(m.role())).map(MessageRow::content).toList();
        String previous = asked.isEmpty() ? null : asked.get(0);

        // The question as asked is routed first: a rewrite from history must not change a self-contained question
        // ("Đơn hàng gần nhất?" stays an orders question whatever was asked before).
        String query = question;
        Route route = router.route(question);
        if (!route.hasSalesData() && !route.dates().isEmpty()) {
            // A follow-up naming only a period ("còn hôm qua?") keeps the subject of the latest question that had one.
            for (String earlier : asked.subList(0, Math.min(asked.size(), HISTORY_MESSAGES / 2))) {
                Route followUp = router.followUp(earlier, route.dates());
                if (followUp.hasSalesData()) {
                    route = followUp;
                    break;
                }
            }
        }
        if (!route.hasSalesData() && !history.isEmpty() && chat.enabled()) {
            // A follow-up the router cannot place on its own ("còn nhân viên kho thì sao?", "mức phạt là bao nhiêu?"):
            // the model makes it standalone, then it is routed again and used for the document search.
            query = rewrite(question, history);
            if (!query.equals(question)) route = router.route(query);
        }
        List<ContextItem> context = gather(route, query, previous, asker);
        Draft draft = context.isEmpty()
                ? new Draft("NO_EVIDENCE", NO_EVIDENCE_ANSWER, List.of(), chat.enabled() ? "LLM" : "TEMPLATE")
                : answer(question, history, context);

        int sequence = conversations.nextSequence(tenantId, conversationId);
        MessageRow questionRow = conversations.insertMessage(tenantId, conversationId, sequence, "USER", question, null, null);
        MessageRow answered = conversations.insertMessage(tenantId, conversationId, sequence + 1, "ASSISTANT", draft.answer(),
                citationsJson(draft.citations()), draft.status());
        conversations.touch(tenantId, conversationId, title(question));

        ConversationView conversation = require(tenantId, asker.userId(), conversationId);
        List<MessageView> views = toViews(tenantId, List.of(questionRow, answered));
        return new AskResult(conversation, views.get(0), views.get(1), draft.generator(), ChatViews.DISCLAIMER);
    }

    /** The question as one standalone sentence for retrieval; the question itself when the model fails. */
    private String rewrite(String question, List<MessageRow> history) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatMessage("system", REWRITE_PROMPT));
        appendHistory(messages, history);
        messages.add(new ChatMessage("user", today() + "CÂU HỎI: " + question));
        for (String model : chat.models()) {
            try {
                String query = json.readTree(chat.complete(model, messages, REWRITE_SCHEMA)).path("query").asString("").strip();
                if (!query.isEmpty() && query.length() <= MAX_QUESTION_LENGTH) return query;
                log.warn("Question rewrite by {} returned no usable query", model);
            } catch (DomainException | JacksonException e) {
                log.warn("Question rewrite by {} failed: {}", model, e.getMessage());
            }
        }
        log.warn("No model rewrote the question; searching with the question as asked");
        return question;
    }

    /** Runs the route and numbers its sources; the same passage is offered once. */
    private List<ContextItem> gather(Route route, String query, String previous, Asker asker) {
        List<ContextSource> sources = new ArrayList<>();
        for (Action action : route.actions()) {
            if ("documents".equals(action.tool())) {
                List<ContextSource> passages = searchDocuments(asker, query, route.legal());
                if (passages.isEmpty() && previous != null) {
                    // A terse follow-up ("còn mức phạt thì sao?") carries little on its own: retry with the previous question.
                    passages = searchDocuments(asker, previous + " " + query, route.legal());
                }
                sources.addAll(passages);
            } else {
                sources.add(tools.run(action.tool(), action.args(), asker.caller()));
            }
        }
        List<ContextItem> context = new ArrayList<>();
        Set<Map<String, Object>> seen = new HashSet<>();
        for (ContextSource source : sources) {
            if (context.size() == MAX_SOURCES) break;
            if (seen.add(source.citation())) context.add(new ContextItem(context.size() + 1, source));
        }
        return context;
    }

    /** Legal documents first for a legal question, store documents first otherwise. */
    private List<ContextSource> searchDocuments(Asker asker, String query, boolean legal) {
        List<String> order = legal ? List.of(StoreDocumentService.LAW, StoreDocumentService.STORE)
                : List.of(StoreDocumentService.STORE, StoreDocumentService.LAW);
        List<ContextSource> sources = new ArrayList<>();
        for (String category : order) {
            if (StoreDocumentService.STORE.equals(category) && !asker.canUseStoreDocuments()) continue;
            int limit = sources.isEmpty() ? MAIN_PASSAGES : OTHER_PASSAGES;
            documents.search(asker.tenantId(), Set.of(category), query, limit).forEach(c -> sources.add(documentSource(c)));
        }
        return sources;
    }

    private static ContextSource documentSource(ChunkRow chunk) {
        String label = StoreDocumentService.LAW.equals(chunk.category()) ? "Văn bản pháp luật" : "Tài liệu cửa hàng";
        Map<String, Object> citation = Map.of("kind", ContextSource.DOCUMENT, "category", chunk.category(),
                "chunkId", chunk.chunkId().toString(), "documentId", chunk.documentId().toString(),
                "fileName", chunk.fileName(), "location", chunk.location());
        return new ContextSource(ContextSource.DOCUMENT, label + " – " + chunk.fileName() + ", " + chunk.location(),
                chunk.content(), citation);
    }

    private Draft answer(String question, List<MessageRow> history, List<ContextItem> context) {
        if (!chat.enabled()) return template(context);
        List<ChatMessage> prompt = prompt(question, history, context);
        // Each model in turn: the next one gets the question when one fails or writes an answer the checks reject.
        for (String model : chat.models()) {
            try {
                Draft draft = parse(chat.complete(model, prompt, ANSWER_SCHEMA), context);
                String problem = draft == null ? "no answer text or no valid citation" : problem(draft, question, context);
                // The data was fetched for this very question: "no evidence" from the model is a misreading of it.
                if (problem == null && "NO_EVIDENCE".equals(draft.status())
                        && context.stream().anyMatch(item -> ContextSource.DATA.equals(item.source().kind()))) {
                    problem = "NO_EVIDENCE although store data was retrieved";
                }
                if (problem == null) {
                    log.info("Answer written by {}", model);
                    return draft;
                }
                log.warn("Answer from {} rejected ({})", model, problem);
            } catch (DomainException | JacksonException e) {
                log.warn("Chat model {} unavailable: {}", model, e.getMessage());
            }
        }
        log.warn("No model gave a usable answer; using the template answer");
        return template(context);
    }

    private List<ChatMessage> prompt(String question, List<MessageRow> history, List<ContextItem> context) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatMessage("system", ANSWER_PROMPT));
        appendHistory(messages, history);
        StringBuilder user = new StringBuilder(today()).append("NGỮ CẢNH:\n");
        for (ContextItem item : context) {
            user.append('[').append(item.index()).append("] ").append(item.source().header()).append('\n')
                    .append(clip(item.source(), ContextSource.DATA.equals(item.source().kind()) ? DATA_CONTEXT_CHARS : CONTEXT_CHARS)).append("\n\n");
        }
        user.append("CÂU HỎI: ").append(question);
        messages.add(new ChatMessage("user", user.toString()));
        return messages;
    }

    /** "hôm qua", "tháng này" in a question or the sources only make sense with the date. */
    private String today() {
        return "Hôm nay là " + TODAY.format(LocalDate.now(clock)) + " (giờ Việt Nam).\n";
    }

    private static void appendHistory(List<ChatMessage> messages, List<MessageRow> history) {
        int from = Math.max(0, history.size() - HISTORY_MESSAGES);
        for (MessageRow row : history.subList(from, history.size())) {
            messages.add(new ChatMessage("USER".equals(row.role()) ? "user" : "assistant", row.content()));
        }
    }

    /** Null when the model's JSON is unusable (so the caller falls back); unknown citation indexes are dropped. */
    private Draft parse(String reply, List<ContextItem> context) {
        JsonNode node = json.readTree(reply);
        String status = node.path("status").asString("").trim().toUpperCase(Locale.ROOT);
        if ("NO_EVIDENCE".equals(status)) return new Draft(status, NO_EVIDENCE_ANSWER, List.of(), "LLM");
        if ("OUT_OF_SCOPE".equals(status)) return new Draft(status, OUT_OF_SCOPE_ANSWER, List.of(), "LLM");
        // Some models open with stray punctuation (": Quyền của ...").
        String answer = node.path("answer").asString("").replaceFirst("^[\\s:;,.\\-]+", "").trim();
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

    /**
     * Every number in the answer (citation marks aside) must appear in the sources or the question, separators ignored:
     * "1.200.000 đ" matches "1200000". A model that computed, rounded or invented a figure is not trusted.
     */
    /** Why an answer cannot be shown, or null: a number absent from the sources, or no Vietnamese at all. */
    static String problem(Draft draft, String question, List<ContextItem> context) {
        if (!"ANSWERED".equals(draft.status())) return null;
        if (!VIETNAMESE.matcher(draft.answer()).find()) return "not written in Vietnamese";
        String number = ungroundedNumber(draft, question, context);
        if (number != null) return "number " + number + " is not in the sources";
        String item = unknownListItem(draft, context);
        return item == null ? null : "list item \"" + item + "\" is not in the data";
    }

    /**
     * The first list item whose name is not in the retrieved store data. Names in such a list (products, staff,
     * permissions) are copied from the data; one that is not there was misspelt by the model ("Áo số mi" for "Áo sơ mi").
     */
    private static String unknownListItem(Draft draft, List<ContextItem> context) {
        String data = context.stream().filter(item -> ContextSource.DATA.equals(item.source().kind()))
                .map(item -> item.source().content()).collect(Collectors.joining("\n")).toLowerCase(Locale.ROOT);
        if (data.isEmpty()) return null;
        Matcher item = LIST_ITEM.matcher(draft.answer());
        while (item.find()) {
            String name = item.group(1).strip();
            if (!data.contains(name.toLowerCase(Locale.ROOT))) return name;
        }
        return null;
    }

    private static String ungroundedNumber(Draft draft, String question, List<ContextItem> context) {
        StringBuilder known = new StringBuilder(digits(question));
        for (ContextItem item : context) known.append(' ').append(digits(item.source().header())).append(' ').append(digits(item.source().content()));
        String haystack = known.toString();
        Matcher figure = FIGURE.matcher(CITATION_MARK.matcher(draft.answer()).replaceAll(" "));
        while (figure.find()) {
            String number = figure.group().replaceAll("[.,]", "");
            if (!number.isEmpty() && !haystack.contains(number)) return figure.group();
        }
        return null;
    }

    private static String digits(String text) {
        return text == null ? "" : text.replaceAll("(?<=\\d)[.,](?=\\d)", "");
    }

    /**
     * No usable model answer: the data the question asked for (every sales or store data source, each answering one part
     * of it), or else the single most relevant document passage, so the answer is grounded by construction.
     */
    private static Draft template(List<ContextItem> context) {
        List<ContextItem> cited = context.stream().filter(item -> ContextSource.DATA.equals(item.source().kind())).toList();
        StringBuilder text = new StringBuilder();
        if (cited.isEmpty()) {
            ContextItem top = context.get(0);
            cited = List.of(top);
            text.append("Theo ").append(top.source().header()).append(":\n").append(clip(top.source(), 800));
        } else {
            for (ContextItem item : cited) {
                if (!text.isEmpty()) text.append("\n\n");
                if (cited.size() > 1) text.append(item.source().citation().get("title")).append(":\n");
                text.append(clip(item.source(), DATA_CONTEXT_CHARS));
            }
        }
        return new Draft("ANSWERED", text.toString(), cited, "TEMPLATE");
    }

    // ---- citations -------------------------------------------------------------------------------------------------

    private String citationsJson(List<ContextItem> cited) {
        return json.writeValueAsString(cited.stream().map(item -> item.source().citation()).toList());
    }

    /**
     * Stored citations as shown: a passage of a file deleted since is no longer current; sales figures are a record of the
     * moment the question was asked. Citations of the former shared legal graph (stored without a kind) no longer have a
     * source and are shown as not current.
     */
    private List<MessageView> toViews(UUID tenantId, List<MessageRow> rows) {
        Map<MessageRow, List<JsonNode>> stored = new LinkedHashMap<>();
        Set<UUID> documentIds = new LinkedHashSet<>();
        for (MessageRow row : rows) {
            List<JsonNode> list = new ArrayList<>();
            if (row.citationsJson() != null) {
                for (JsonNode c : json.readTree(row.citationsJson())) {
                    list.add(c);
                    if (ContextSource.DOCUMENT.equals(c.path("kind").asString(""))) {
                        documentIds.add(UUID.fromString(c.path("documentId").asString()));
                    }
                }
            }
            stored.put(row, list);
        }
        Set<UUID> existing = new HashSet<>(storeDocuments.existing(tenantId, documentIds));
        List<MessageView> views = new ArrayList<>();
        for (MessageRow row : rows) {
            List<CitationView> citations = new ArrayList<>();
            for (JsonNode c : stored.get(row)) citations.add(citation(c, existing));
            views.add(new MessageView(row.messageId(), row.sequenceNo(), row.role(), row.content(), citations, row.answerStatus(),
                    row.createdAt()));
        }
        return views;
    }

    private static CitationView citation(JsonNode c, Set<UUID> existing) {
        return switch (c.path("kind").asString("")) {
            case ContextSource.DOCUMENT -> {
                UUID documentId = UUID.fromString(c.path("documentId").asString());
                yield new CitationView(ContextSource.DOCUMENT, c.path("category").asString(StoreDocumentService.STORE),
                        UUID.fromString(c.path("chunkId").asString()), documentId, c.path("fileName").asString(),
                        c.path("location").asString(), existing.contains(documentId));
            }
            case ContextSource.DATA -> new CitationView(ContextSource.DATA, null, null, null, c.path("title").asString(), null, true);
            default -> new CitationView("LAW", StoreDocumentService.LAW, null, null,
                    (c.path("docNumber").asString("") + " " + c.path("label").asString("")).strip(), c.path("path").asString(""), false);
        };
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    /** Sales data keeps its line breaks (lists of days, orders, movements); other text is flattened. */
    private static String clip(ContextSource source, int max) {
        String text = ContextSource.DATA.equals(source.kind())
                ? source.content().strip()
                : source.content().replaceAll("\\s+", " ").trim();
        return text.length() <= max ? text : text.substring(0, max).trim() + "…";
    }

    private static String title(String question) {
        return question.length() <= TITLE_LENGTH ? question : question.substring(0, TITLE_LENGTH).trim() + "…";
    }
}
