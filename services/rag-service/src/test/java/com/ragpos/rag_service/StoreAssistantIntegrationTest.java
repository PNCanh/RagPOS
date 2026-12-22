package com.ragpos.rag_service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.http.MediaType.APPLICATION_OCTET_STREAM;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The assistant over the owner's uploaded documents and the household's sales data (services stubbed). */
class StoreAssistantIntegrationTest extends LawDatabaseTest {

    @Autowired
    MockMvc mockMvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    StubChatConfig.StubChat chat;
    @Autowired
    StubBusinessDataConfig.StubBusinessData data;

    private final UUID tenant = UUID.randomUUID();
    private final UUID ownerId = UUID.randomUUID();

    @BeforeEach
    void reset() {
        chat.reset();
        data.reset();
    }

    private String owner() {
        return TestTokens.accessToken(tenant, ownerId, "OWNER", List.of("law.access", "knowledge.manage", "report.view"));
    }

    private String staff() {
        return TestTokens.accessToken(tenant, UUID.randomUUID(), "SALES_STAFF", List.of("law.access"));
    }

    private JsonNode read(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode upload(String token, String fileName, String category, String text) throws Exception {
        return read(mockMvc.perform(post("/api/knowledge/documents").queryParam("fileName", fileName).queryParam("category", category)
                        .header("Authorization", "Bearer " + token).contentType(APPLICATION_OCTET_STREAM)
                        .content(text.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isCreated()).andReturn());
    }

    private String conversation(String token) throws Exception {
        return read(mockMvc.perform(post("/api/law/conversations").header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated()).andReturn()).get("conversationId").asString();
    }

    private JsonNode ask(String token, String question) throws Exception {
        return askIn(token, conversation(token), question);
    }

    private JsonNode askIn(String token, String conversationId, String question) throws Exception {
        return read(mockMvc.perform(post("/api/law/conversations/" + conversationId + "/messages")
                        .header("Authorization", "Bearer " + token).contentType(APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("content", question))))
                .andExpect(status().isOk()).andReturn());
    }

    private String shown() {
        return chat.lastPrompt().get(chat.lastPrompt().size() - 1).content();
    }

    @Test
    void ownerUploadsListsAndDeletesDocumentsOfTheirOwnHousehold() throws Exception {
        JsonNode document = upload(owner(), "lich-su-kien.txt", "STORE", "Lịch sự kiện\nNgày 24/12: giảm 10% đồ uống mừng Giáng sinh.");
        assertThat(document.get("fileType").asString()).isEqualTo("TXT");
        assertThat(document.get("category").asString()).isEqualTo("STORE");
        assertThat(document.get("chunkCount").asInt()).isEqualTo(1);
        String documentId = document.get("documentId").asString();

        mockMvc.perform(get("/api/knowledge/documents").header("Authorization", "Bearer " + owner()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].fileName").value("lich-su-kien.txt"));
        // Same bytes again, missing category, unsupported type, empty body.
        mockMvc.perform(post("/api/knowledge/documents").queryParam("fileName", "ban-sao.txt").queryParam("category", "STORE")
                        .header("Authorization", "Bearer " + owner()).contentType(APPLICATION_OCTET_STREAM)
                        .content("Lịch sự kiện\nNgày 24/12: giảm 10% đồ uống mừng Giáng sinh.".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("DOCUMENT_EXISTS"));
        mockMvc.perform(post("/api/knowledge/documents").queryParam("fileName", "khac.txt").queryParam("category", "OTHER")
                        .header("Authorization", "Bearer " + owner()).contentType(APPLICATION_OCTET_STREAM).content("abc".getBytes()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("CATEGORY_REQUIRED"));
        mockMvc.perform(post("/api/knowledge/documents").queryParam("fileName", "anh.png").queryParam("category", "STORE")
                        .header("Authorization", "Bearer " + owner()).contentType(APPLICATION_OCTET_STREAM).content(new byte[]{1, 2, 3}))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("UNSUPPORTED_FILE_TYPE"));
        mockMvc.perform(post("/api/knowledge/documents").queryParam("fileName", "rong.txt").queryParam("category", "STORE")
                        .header("Authorization", "Bearer " + owner()).contentType(APPLICATION_OCTET_STREAM).content(new byte[0]))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("FILE_EMPTY"));

        // Staff without knowledge.manage cannot manage documents; another household sees nothing of this one.
        mockMvc.perform(get("/api/knowledge/documents").header("Authorization", "Bearer " + staff()))
                .andExpect(status().isForbidden());
        String otherOwner = TestTokens.accessToken(UUID.randomUUID(), UUID.randomUUID(), "OWNER", List.of("law.access", "knowledge.manage"));
        mockMvc.perform(get("/api/knowledge/documents").header("Authorization", "Bearer " + otherOwner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(delete("/api/knowledge/documents/" + documentId).header("Authorization", "Bearer " + otherOwner))
                .andExpect(status().isNotFound());

        mockMvc.perform(delete("/api/knowledge/documents/" + documentId).header("Authorization", "Bearer " + owner()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/knowledge/documents").header("Authorization", "Bearer " + owner()))
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void answersFromUploadedDocumentsAndMarksCitationsOfDeletedFiles() throws Exception {
        String documentId = upload(owner(), "su-kien.txt", "STORE",
                "Sự kiện sắp tới của cửa hàng\nNgày 24/12/2026: giảm 10% toàn bộ đồ uống mừng Giáng sinh.\n"
                        + "Ngày 31/12/2026: mở cửa đến 23 giờ đón năm mới.").get("documentId").asString();
        JsonNode result = ask(owner(), "Sự kiện sắp tới của cửa hàng là gì?");

        assertThat(data.calls).isEmpty();
        assertThat(shown()).contains("[1] Tài liệu cửa hàng – su-kien.txt, dòng 1–3").contains("mở cửa đến 23 giờ");
        JsonNode citation = result.get("answer").get("citations").get(0);
        assertThat(citation.get("kind").asString()).isEqualTo("DOCUMENT");
        assertThat(citation.get("category").asString()).isEqualTo("STORE");
        assertThat(citation.get("title").asString()).isEqualTo("su-kien.txt");
        assertThat(citation.get("location").asString()).isEqualTo("dòng 1–3");
        assertThat(citation.get("current").asBoolean()).isTrue();

        mockMvc.perform(delete("/api/knowledge/documents/" + documentId).header("Authorization", "Bearer " + owner()))
                .andExpect(status().isNoContent());
        String conversationId = result.get("conversation").get("conversationId").asString();
        JsonNode detail = read(mockMvc.perform(get("/api/law/conversations/" + conversationId).header("Authorization", "Bearer " + owner()))
                .andExpect(status().isOk()).andReturn());
        assertThat(detail.get("messages").get(1).get("citations").get(0).get("current").asBoolean()).isFalse();
    }

    @Test
    void legalDocumentsComeFirstForLegalQuestionsAndStoreDocumentsStayWithTheirManagers() throws Exception {
        upload(owner(), "thue-ho-kinh-doanh.txt", "LAW",
                "Hộ kinh doanh doanh thu từ 100 triệu đồng/năm trở xuống không phải nộp thuế GTGT và thuế TNCN.");
        upload(owner(), "ghi-chu-thue.txt", "STORE", "Ghi chú: nộp thuế khoán quý I trước ngày 31/01 tại chi cục thuế quận.");
        upload(owner(), "noi-quy.txt", "STORE", "Nội quy: nhân viên ca sáng có mặt lúc 6 giờ 30.");

        ask(owner(), "Hộ kinh doanh phải nộp thuế khi doanh thu bao nhiêu?");
        assertThat(data.calls).isEmpty();
        assertThat(shown()).contains("[1] Văn bản pháp luật – thue-ho-kinh-doanh.txt").contains("Tài liệu cửa hàng – ghi-chu-thue.txt");

        // Staff see the legal documents but never the owner's store documents.
        ask(staff(), "Hộ kinh doanh phải nộp thuế khi doanh thu bao nhiêu?");
        assertThat(shown()).contains("thue-ho-kinh-doanh.txt").doesNotContain("ghi-chu-thue.txt");
        JsonNode result = ask(staff(), "Nhân viên ca sáng có mặt lúc mấy giờ?");
        assertThat(result.get("answer").get("answerStatus").asString()).isEqualTo("NO_EVIDENCE");
    }

    @Test
    void readsRevenueWithTheCallersCredentialsAndCitesTheFigures() throws Exception {
        chat.reply("{\"status\":\"ANSWERED\",\"answer\":\"Ngày 21/12/2026 doanh thu thuần là 1.200.000 đ [1].\",\"citations\":[1]}");
        JsonNode result = ask(owner(), "Thu nhập ngày 12/21/2026 là bao nhiêu?");

        assertThat(data.calls).containsExactly("revenue 2026-12-21 2026-12-21");
        // The asker's own access token is forwarded, so the sales services apply their permissions and tenant.
        assertThat(data.callers.get(0).authorization()).startsWith("Bearer ey");
        assertThat(shown()).contains("[1] Dữ liệu bán hàng – Doanh thu ngày 21/12/2026")
                .contains("doanh thu thuần (bán trừ hoàn): 1.200.000 đ").contains("số đơn hoàn tất: 8")
                .contains("tiền mặt 750.000 đ").contains("09:55 22/12/2026");
        JsonNode answer = result.get("answer");
        assertThat(result.get("generator").asString()).isEqualTo("LLM");
        assertThat(answer.get("content").asString()).contains("1.200.000");
        assertThat(answer.get("citations").get(0).get("kind").asString()).isEqualTo("DATA");
        assertThat(answer.get("citations").get(0).get("title").asString()).isEqualTo("Doanh thu ngày 21/12/2026");
    }

    @Test
    void replacesAnAnswerWhoseFiguresAreNotInTheSources() throws Exception {
        chat.reply("{\"status\":\"ANSWERED\",\"answer\":\"Doanh thu hôm qua khoảng 1.500.000 đ [1].\",\"citations\":[1]}");
        JsonNode result = ask(owner(), "Doanh thu hôm qua là bao nhiêu?");
        assertThat(result.get("generator").asString()).isEqualTo("TEMPLATE");
        assertThat(result.get("answer").get("content").asString()).contains("1.200.000 đ").doesNotContain("1.500.000");
    }

    @Test
    void answersSalesQuestionsWithoutAModel() throws Exception {
        chat.enabled(false);
        JsonNode result = ask(owner(), "Doanh thu hôm nay?");
        assertThat(data.calls).containsExactly("revenue 2026-12-22 2026-12-22");
        assertThat(result.get("generator").asString()).isEqualTo("TEMPLATE");
        // The template answers with the figures themselves, citing only that source.
        assertThat(result.get("answer").get("content").asString()).startsWith("Khoảng thời gian: ngày 22/12/2026")
                .contains("doanh thu thuần (bán trừ hoàn): 1.200.000 đ").doesNotContain("[1]");
        assertThat(result.get("answer").get("citations")).hasSize(1);
        assertThat(chat.lastPrompt()).isEmpty();
        assertThat(chat.lastRewritePrompt()).isEmpty();
    }

    @Test
    void followUpsKeepTheSubjectOfThePreviousQuestion() throws Exception {
        String id = conversation(owner());
        askIn(owner(), id, "Doanh thu hôm nay là bao nhiêu?");
        // A bare period inherits the previous question's subject without asking the model.
        askIn(owner(), id, "Còn tháng trước?");
        askIn(owner(), id, "Còn hôm qua?");
        assertThat(data.calls).containsExactly("revenue 2026-12-22 2026-12-22", "revenue 2026-11-01 2026-11-30",
                "revenue 2026-12-21 2026-12-21");
        assertThat(chat.lastRewritePrompt()).isEmpty();

        // A self-contained question is routed as asked, whatever came before.
        askIn(owner(), id, "Đơn hàng gần nhất là đơn nào?");
        assertThat(data.calls.get(3)).isEqualTo("orders null null null 0 5");
        assertThat(chat.lastRewritePrompt()).isEmpty();

        // A follow-up the router cannot place is made standalone by the model, then routed.
        chat.rewrite("{\"query\":\"Danh sách nhân viên kho của cửa hàng\"}");
        askIn(owner(), id, "Thế còn bên kho thì sao?");
        assertThat(chat.lastRewritePrompt()).extracting(m -> m.content()).contains("Đơn hàng gần nhất là đơn nào?");
        assertThat(data.calls.get(4)).isEqualTo("staff");
    }

    @Test
    void rejectsAnAnswerNotWrittenInVietnamese() throws Exception {
        chat.reply("{\"status\":\"ANSWERED\",\"answer\":\"Yes\",\"citations\":[1]}");
        JsonNode result = ask(owner(), "Có sản phẩm nào giá dưới 20k không?");
        assertThat(result.get("generator").asString()).isEqualTo("TEMPLATE");
        assertThat(result.get("answer").get("content").asString()).contains("Số sản phẩm thỏa điều kiện: 2.");
    }

    @Test
    void triesTheNextModelWhenOneFailsOrIsRejected() throws Exception {
        chat.models("first", "second", "third");
        chat.reply(StubChatConfig.StubChat.FAIL);
        chat.reply("{\"status\":\"ANSWERED\",\"answer\":\"Có 987654 sản phẩm giá dưới 20.000 đ.\",\"citations\":[1]}");
        chat.reply("{\"status\":\"ANSWERED\",\"answer\":\"Có 2 sản phẩm giá dưới 20.000 đ.\",\"citations\":[1]}");
        JsonNode result = ask(owner(), "Có sản phẩm nào giá dưới 20k không?");
        assertThat(chat.answeringModels).containsExactly("first", "second", "third");
        assertThat(result.get("generator").asString()).isEqualTo("LLM");
        assertThat(result.get("answer").get("content").asString()).isEqualTo("Có 2 sản phẩm giá dưới 20.000 đ.");
    }

    @Test
    void rejectsAListWhoseNamesAreNotInTheData() throws Exception {
        chat.models("first", "second");
        chat.reply("{\"status\":\"ANSWERED\",\"answer\":\"Có 2 sản phẩm:\\n- Bánh ABC\\n- Kẹo bặc hà\",\"citations\":[1]}");
        chat.reply("{\"status\":\"ANSWERED\",\"answer\":\"Có 2 sản phẩm:\\n- Bánh ABC (SKU ABC-1): 15.000 đ\\n- Kẹo bạc hà: 5.000 đ\",\"citations\":[1]}");
        JsonNode result = ask(owner(), "Có sản phẩm nào giá dưới 20k không?");
        assertThat(chat.answeringModels).containsExactly("first", "second");
        assertThat(result.get("answer").get("content").asString()).contains("- Kẹo bạc hà: 5.000 đ");
    }

    @Test
    void countsTodaysOrdersInTheStoreTimeZoneAndListsTheLatest() throws Exception {
        ask(owner(), "Hôm nay có bao nhiêu đơn hàng?");
        // 22/12 in Vietnam is [21/12 17:00Z, 22/12 17:00Z).
        assertThat(data.calls).containsExactly("orders 2026-12-21T17:00:00Z 2026-12-22T17:00:00Z null 0 100");
        assertThat(shown()).contains("Đơn hàng tạo trong khoảng ngày 22/12/2026: 3 đơn (Hoàn tất: 2, Đã hủy: 1)")
                .contains("Tổng tiền các đơn hoàn tất trong danh sách: 210.000 đ")
                .contains("- Đơn HD-0042 tạo lúc 09:30 22/12/2026: Hoàn tất, tổng 150.000 đ");

        ask(owner(), "Đơn hàng gần nhất là đơn nào?");
        assertThat(data.calls.get(1)).isEqualTo("orders null null null 0 5");
        assertThat(shown()).contains("5 đơn hàng mới nhất (mới nhất trước):").contains("HD-0042");
    }

    @Test
    void reportsStockAndMovementsOfAProductAndExplainsMissingPermissions() throws Exception {
        ask(owner(), "Xuất nhập kho của sản phẩm ABC thế nào?");
        assertThat(data.calls.get(0)).isEqualTo("balances ABC");
        assertThat(data.calls.get(1)).startsWith("ledger " + StubBusinessDataConfig.PRODUCT + " 2026-11-21T17:00:00Z 2026-12-22T17:00:00Z");
        assertThat(shown()).contains("Sản phẩm Bánh ABC (SKU ABC-1): tồn thực tế 120 gói, đang giữ cho đơn 5, có thể bán 115 gói")
                .contains("tổng nhập 100 gói, tổng xuất 10 gói (Xuất bán -10, Nhập kho +100)")
                .contains("phiếu PN-007").contains("mặc định 30 ngày gần nhất");

        data.forbidReports = true;
        ask(owner(), "Doanh thu tháng này?");
        assertThat(data.calls.get(2)).isEqualTo("revenue 2026-12-01 2026-12-22");
        assertThat(shown()).contains("Không lấy được dữ liệu: Tài khoản không có quyền xem dữ liệu này.");
    }

    @Test
    void tellsTheOwnerAboutStaffAccountsAndTheirPermissions() throws Exception {
        chat.enabled(false);
        String content = ask(owner(), "Hiện có bao nhiêu tài khoản nhân viên, tính cả quản lý?").get("answer").get("content").asString();
        assertThat(data.calls).containsExactly("staff");
        assertThat(content).contains("Hộ kinh doanh có 5 tài khoản: Chủ hộ 1, Quản lý 1, Nhân viên bán hàng 2, Nhân viên kho 1.")
                .contains("Số tài khoản nhân sự (không tính chủ hộ, gồm cả quản lý): 4 (3 đang hoạt động, 1 đang bị khóa)")
                .contains("- Trần Minh (Quản lý, đang hoạt động): email minh@example.com, SĐT 0901000001, đăng nhập gần nhất 09:00 21/12/2026");

        data.reset();
        content = ask(owner(), "Quyền của Lê Lan là gì?").get("answer").get("content").asString();
        assertThat(data.calls).containsExactly("staff", "permissions LAN");
        assertThat(content).contains("Quyền của Lê Lan (Nhân viên bán hàng): 3 quyền hiệu lực")
                .contains("Tra cứu tồn kho, lượng giữ và danh sách sắp hết hàng (inventory.read)")
                .contains("Được cấp thêm ngoài vai trò: inventory.read").contains("Bị thu hồi so với vai trò: law.access");
    }

    @Test
    void findsProductsByPriceStockAndName() throws Exception {
        chat.enabled(false);
        String content = ask(owner(), "Sản phẩm nào giá dưới 20k?").get("answer").get("content").asString();
        assertThat(content).contains("Danh mục sản phẩm của cửa hàng: 3 sản phẩm (2 đang kinh doanh, 1 ngừng kinh doanh).")
                .contains("Điều kiện lọc: giá bán đến 20.000 đ. Số sản phẩm thỏa điều kiện: 2.")
                .contains("- Bánh ABC (SKU ABC-1, danh mục Bánh kẹo, mã vạch 8930001): giá bán 15.000 đ/gói; tồn 120 gói, có thể bán 115")
                .contains("Kẹo bạc hà").doesNotContain("Sữa tươi");

        content = ask(owner(), "Những mặt hàng nào sắp hết hàng?").get("answer").get("content").asString();
        assertThat(content).contains("Số sản phẩm thỏa điều kiện: 2.").contains("Sữa tươi 1L").contains("– SẮP HẾT")
                .contains("Kẹo bạc hà").contains("– HẾT HÀNG").doesNotContain("Bánh ABC");

        data.reset();
        content = ask(owner(), "Giá của Bánh ABC là bao nhiêu?").get("answer").get("content").asString();
        assertThat(data.calls).containsExactly("catalog Bánh ABC", "balances Bánh ABC");
        assertThat(content).contains("Sản phẩm khớp \"Bánh ABC\": 1 sản phẩm").contains("giá bán 15.000 đ/gói");
    }

    @Test
    void citesOnlyTheSourcesTheAnswerUsed() throws Exception {
        upload(owner(), "noi-quy.txt", "STORE", "Nội quy: nhân viên ca sáng có mặt lúc 6 giờ 30.");
        chat.reply("{\"status\":\"ANSWERED\",\"answer\":\"Cửa hàng có 4 tài khoản nhân sự.\",\"citations\":[1]}");
        JsonNode answer = ask(owner(), "Có bao nhiêu nhân viên?").get("answer");
        assertThat(answer.get("content").asString()).isEqualTo("Cửa hàng có 4 tài khoản nhân sự.");
        assertThat(answer.get("citations")).hasSize(1);
        assertThat(answer.get("citations").get(0).get("title").asString()).isEqualTo("Tài khoản nhân sự");
    }

    @Test
    void showsTheRetrievedDataWhenTheModelSaysThereIsNone() throws Exception {
        chat.reply("{\"status\":\"NO_EVIDENCE\",\"answer\":\"\",\"citations\":[]}");
        JsonNode result = ask(owner(), "Doanh thu hôm qua là bao nhiêu?");
        assertThat(result.get("generator").asString()).isEqualTo("TEMPLATE");
        assertThat(result.get("answer").get("answerStatus").asString()).isEqualTo("ANSWERED");
        assertThat(result.get("answer").get("content").asString()).contains("1.200.000 đ");
        // The model is told the date, so "hôm qua" means something to it.
        assertThat(shown()).startsWith("Hôm nay là Thứ Ba, ngày 22/12/2026 (giờ Việt Nam).");
    }
}
