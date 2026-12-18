package com.ragpos.rag_service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** SRS 2.2.5.2: grounded answers with citations, out-of-scope and no-evidence handling, conversation history. */
class LawAssistantIntegrationTest extends LawDatabaseTest {

    @Autowired
    MockMvc mockMvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    StubChatConfig.StubChat chat;

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID OWNER = UUID.randomUUID();

    private String owner() {
        return TestTokens.accessToken(TENANT, OWNER, "OWNER", List.of("law.access", "sales.order.create"));
    }

    private String otherStaff() {
        return TestTokens.accessToken(TENANT, UUID.randomUUID(), "SALES_STAFF", List.of("law.access"));
    }

    private JsonNode read(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private String newConversation(String token) throws Exception {
        MvcResult created = mockMvc.perform(post("/api/law/conversations").header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated()).andReturn();
        return read(created).get("conversationId").asString();
    }

    private JsonNode ask(String conversationId, String question) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/law/conversations/" + conversationId + "/messages")
                        .header("Authorization", "Bearer " + owner()).contentType(APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("content", question))))
                .andExpect(status().isOk()).andReturn();
        return read(result);
    }

    @Test
    void answersFromRetrievedTextAndDropsCitationsOutsideTheContext() throws Exception {
        String id = newConversation(owner());
        // The model cites every source it could have seen plus a source 99 that was never shown to it.
        chat.reply("{\"status\":\"ANSWERED\",\"answer\":\"Chậm nhất ngày 30 tháng 01 hằng năm [1][99].\","
                + "\"citations\":[1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, \"[99]\"]}");
        JsonNode result = ask(id, "Hạn nộp lệ phí môn bài hằng năm là khi nào?");

        assertThat(result.get("generator").asString()).isEqualTo("LLM");
        assertThat(result.get("disclaimer").asString()).contains("tham khảo");
        JsonNode answer = result.get("answer");
        assertThat(answer.get("answerStatus").asString()).isEqualTo("ANSWERED");
        assertThat(answer.get("content").asString()).contains("30 tháng 01");
        String shown = chat.lastPrompt().get(chat.lastPrompt().size() - 1).content();
        int offered = (int) java.util.regex.Pattern.compile("(?m)^\\[\\d+\\] ").matcher(shown).results().count();
        assertThat(answer.get("citations")).hasSize(offered).allSatisfy(c -> assertThat(c.get("current").asBoolean()).isTrue());
        List<String> cited = new ArrayList<>();
        answer.get("citations").forEach(c -> cited.add(c.get("docNumber").asString() + " " + c.get("path").asString()));
        assertThat(cited).anyMatch(c -> c.startsWith("02/2099/TT-TEST Điều 2"));
        // In-force documents are offered before the expired decree.
        assertThat(shown.indexOf("01/2099/NĐ-TEST")).isLessThan(shown.indexOf("03/2090/NĐ-TEST"));
        assertThat(result.get("conversation").get("title").asString()).isEqualTo("Hạn nộp lệ phí môn bài hằng năm là khi nào?");

        // The model only saw retrieved passages plus the graph neighbours (the Thông tư guides the decree's Điều 4).
        assertThat(shown).contains("NGỮ CẢNH").contains("02/2099/TT-TEST").contains("CÂU HỎI: Hạn nộp");
        assertThat(chat.lastPrompt().get(0).role()).isEqualTo("system");
    }

    @Test
    void graphNeighboursJoinTheContext() throws Exception {
        String id = newConversation(owner());
        ask(id, "Mức thu lệ phí môn bài theo doanh thu");
        String shown = chat.lastPrompt().get(chat.lastPrompt().size() - 1).content();
        // Điều 4 of the decree is a hit; its GUIDES edge brings in Điều 2 of the Thông tư even if that did not match.
        assertThat(shown).contains("01/2099/NĐ-TEST").contains("Điều 4").contains("hướng dẫn");
    }

    @Test
    void outOfScopeAndNoEvidenceAreReportedInsteadOfGuessed() throws Exception {
        String id = newConversation(owner());
        JsonNode weather = ask(id, "Thời tiết Hà Nội hôm nay thế nào?");
        assertThat(weather.get("answer").get("answerStatus").asString()).isEqualTo("OUT_OF_SCOPE");
        assertThat(weather.get("answer").get("citations")).isEmpty();

        JsonNode rice = ask(id, "Thuế xuất khẩu gạo tính thế nào?");
        assertThat(rice.get("answer").get("answerStatus").asString()).isEqualTo("NO_EVIDENCE");
        assertThat(rice.get("answer").get("content").asString()).contains("chưa có quy định phù hợp");

        // The model itself may decide the context does not answer the question.
        chat.reply("{\"status\":\"NO_EVIDENCE\",\"answer\":\"\",\"citations\":[]}");
        JsonNode declined = ask(id, "Mức thu lệ phí môn bài với doanh thu 100 triệu đồng");
        assertThat(declined.get("answer").get("answerStatus").asString()).isEqualTo("NO_EVIDENCE");
        assertThat(declined.get("generator").asString()).isEqualTo("LLM");
    }

    @Test
    void fallsBackToTemplateWhenTheModelIsUnusable() throws Exception {
        String id = newConversation(owner());
        chat.reply("Sorry, I cannot produce JSON right now.");
        JsonNode result = ask(id, "Hộ kinh doanh dùng máy tính tiền có phải lập hóa đơn điện tử không?");
        assertThat(result.get("generator").asString()).isEqualTo("TEMPLATE");
        JsonNode answer = result.get("answer");
        assertThat(answer.get("answerStatus").asString()).isEqualTo("ANSWERED");
        assertThat(answer.get("content").asString()).startsWith("Theo kho văn bản hiện có").contains("01/2099/NĐ-TEST");
        assertThat(answer.get("citations").size()).isBetween(1, 3);

        // An answer that cites nothing is not grounded: template again.
        chat.reply("{\"status\":\"ANSWERED\",\"answer\":\"Có.\",\"citations\":[]}");
        assertThat(ask(id, "Hóa đơn điện tử có mã của cơ quan thuế").get("generator").asString()).isEqualTo("TEMPLATE");
    }

    @Test
    void historyIsPerUserAndKeepsOrderAndCitations() throws Exception {
        String id = newConversation(owner());
        ask(id, "Thời hạn nộp lệ phí môn bài");
        ask(id, "Còn sổ kế toán thì ghi thế nào?");

        JsonNode detail = read(mockMvc.perform(get("/api/law/conversations/" + id).header("Authorization", "Bearer " + owner()))
                .andExpect(status().isOk()).andReturn());
        List<String> roles = new ArrayList<>();
        detail.get("messages").forEach(m -> roles.add(m.get("sequenceNo").asInt() + ":" + m.get("role").asString()));
        assertThat(roles).containsExactly("1:USER", "2:ASSISTANT", "3:USER", "4:ASSISTANT");
        assertThat(detail.get("messages").get(1).get("citations")).isNotEmpty();
        assertThat(detail.get("messages").get(0).get("citations")).isEmpty();
        assertThat(detail.get("conversation").get("messageCount").asInt()).isEqualTo(4);

        JsonNode list = read(mockMvc.perform(get("/api/law/conversations").header("Authorization", "Bearer " + owner()))
                .andExpect(status().isOk()).andReturn());
        List<String> ids = new ArrayList<>();
        list.forEach(c -> ids.add(c.get("conversationId").asString()));
        assertThat(ids).contains(id);

        // Another user of the same tenant sees neither the list entry nor the conversation.
        JsonNode otherList = read(mockMvc.perform(get("/api/law/conversations").header("Authorization", "Bearer " + otherStaff()))
                .andExpect(status().isOk()).andReturn());
        assertThat(otherList).isEmpty();
        mockMvc.perform(get("/api/law/conversations/" + id).header("Authorization", "Bearer " + otherStaff()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("CONVERSATION_NOT_FOUND"));

        mockMvc.perform(post("/api/law/conversations/" + id + "/messages").header("Authorization", "Bearer " + owner())
                        .contentType(APPLICATION_JSON).content("{\"content\":\"   \"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("QUESTION_REQUIRED"));
        mockMvc.perform(get("/api/law/conversations")).andExpect(status().isUnauthorized());
    }
}
