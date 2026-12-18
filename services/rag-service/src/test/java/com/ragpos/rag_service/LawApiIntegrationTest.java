package com.ragpos.rag_service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** SRS 2.2.5.1: search by keyword / document number / concept, filters, tree browsing, relations, effective status. */
class LawApiIntegrationTest extends LawDatabaseTest {

    @Autowired
    MockMvc mockMvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;

    private static final UUID TENANT = UUID.randomUUID();

    private String staff() {
        return TestTokens.accessToken(TENANT, UUID.randomUUID(), "SALES_STAFF", List.of("law.access", "sales.order.create"));
    }

    private String noLaw() {
        return TestTokens.accessToken(TENANT, UUID.randomUUID(), "WAREHOUSE_STAFF", List.of("inventory.read"));
    }

    private String admin() {
        return TestTokens.accessToken(TENANT, UUID.randomUUID(), "SYSTEM_ADMIN", List.of("law.access"));
    }

    private JsonNode getJson(String url, String token) throws Exception {
        MvcResult result = mockMvc.perform(get(url).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode document(String docNumber) throws Exception {
        for (JsonNode d : getJson("/api/law/documents", staff())) {
            if (docNumber.equals(d.get("docNumber").asString())) return d;
        }
        throw new AssertionError("document not seeded: " + docNumber);
    }

    @Test
    void seedIsLoadedOnceAndListedWithFilters() throws Exception {
        JsonNode all = getJson("/api/law/documents", staff());
        assertThat(all).hasSize(3);
        // Expired documents sort last.
        assertThat(all.get(2).get("effectiveStatus").asString()).isEqualTo("HET_HIEU_LUC");
        JsonNode decree = document("01/2099/NĐ-TEST");
        assertThat(decree.get("articleCount").asInt()).isEqualTo(3);
        assertThat(decree.get("sourceVersion").asInt()).isEqualTo(1);

        assertThat(getJson("/api/law/documents?type=THONG_TU", staff())).hasSize(1);
        assertThat(getJson("/api/law/documents?field=DANG_KY_KD", staff())).hasSize(1);
        assertThat(getJson("/api/law/documents?status=CON_HIEU_LUC", staff())).hasSize(2);
        // By document number fragment and by (unaccented) title words.
        assertThat(getJson("/api/law/documents?q=02/2099", staff())).hasSize(1);
        assertThat(getJson("/api/law/documents?q=huong dan ke khai", staff())).hasSize(1);

        mockMvc.perform(get("/api/law/documents?type=QUYET_DINH").header("Authorization", "Bearer " + staff()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_FILTER"));
        mockMvc.perform(get("/api/law/documents").header("Authorization", "Bearer " + noLaw()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/law/documents")).andExpect(status().isUnauthorized());
    }

    @Test
    void documentTreeAndRelationsAreExposed() throws Exception {
        String decreeId = document("01/2099/NĐ-TEST").get("documentId").asString();
        JsonNode detail = getJson("/api/law/documents/" + decreeId, staff());
        JsonNode nodes = detail.get("nodes");
        assertThat(nodes).hasSize(9);
        List<String> labels = new ArrayList<>();
        nodes.forEach(n -> labels.add(n.get("label").asString()));
        assertThat(labels).containsExactly("Chương I", "Điều 1", "Khoản 1", "Khoản 2", "Chương II", "Điều 4", "Khoản 1", "Khoản 2", "Điều 5");
        JsonNode clause = nodes.get(6);
        assertThat(clause.get("path").asString()).isEqualTo("Chương II › Điều 4 › Khoản 1");
        assertThat(clause.get("parentId").asString()).isEqualTo(nodes.get(5).get("nodeId").asString());
        assertThat(nodes.get(0).get("parentId").isNull()).isTrue();

        // The Thông tư's GUIDES edge and the internal REFERS edge are both visible from the decree; the dangling one is not.
        JsonNode relations = detail.get("relations");
        List<String> kinds = new ArrayList<>();
        relations.forEach(r -> kinds.add(r.get("relationType").asString() + ":" + r.get("from").get("docNumber").asString()
                + "->" + r.get("to").get("label").asString()));
        assertThat(kinds).containsExactlyInAnyOrder("REFERS:01/2099/NĐ-TEST->Điều 4", "GUIDES:02/2099/TT-TEST->Điều 4");

        String articleId = nodes.get(5).get("nodeId").asString();
        JsonNode node = getJson("/api/law/nodes/" + articleId, staff());
        assertThat(node.get("node").get("heading").asString()).isEqualTo("Mức thu lệ phí môn bài");
        assertThat(node.get("document").get("docNumber").asString()).isEqualTo("01/2099/NĐ-TEST");
        assertThat(node.get("ancestors")).hasSize(1);
        assertThat(node.get("ancestors").get(0).get("label").asString()).isEqualTo("Chương II");
        assertThat(node.get("children")).hasSize(2);
        assertThat(node.get("relations")).hasSize(2);

        mockMvc.perform(get("/api/law/nodes/" + UUID.randomUUID()).header("Authorization", "Bearer " + staff()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("NODE_NOT_FOUND"));
    }

    @Test
    void searchIsAccentInsensitiveHybridAndCollapsesClausesIntoArticles() throws Exception {
        JsonNode result = getJson("/api/law/search?q=le phi mon bai", staff());
        assertThat(result.get("semantic").asBoolean()).isTrue();
        assertThat(result.get("total").asInt()).isGreaterThanOrEqualTo(3);
        List<String> paths = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        for (JsonNode hit : result.get("hits")) {
            paths.add(hit.get("node").get("docNumber").asString() + " " + hit.get("node").get("path").asString());
            ids.add(hit.get("node").get("nodeId").asString());
            assertThat(hit.get("score").asDouble()).isPositive();
            assertThat(hit.get("node").get("effectiveStatus").asString()).isNotEmpty();
        }
        // Clause hits replace their own article: "Điều 1" matches but so does its "Khoản 1", so only the clause stays.
        assertThat(paths).contains("01/2099/NĐ-TEST Chương I › Điều 1 › Khoản 1");
        assertThat(paths).doesNotContain("01/2099/NĐ-TEST Chương I › Điều 1");
        // Only the article of the Thông tư names the fee, so the article itself is the hit there.
        assertThat(paths).contains("02/2099/TT-TEST Điều 2");
        assertThat(paths).doesNotContain("02/2099/TT-TEST Điều 2 › Khoản 1");
        // The expired decree matches too but a status filter removes it.
        assertThat(paths).anyMatch(p -> p.startsWith("03/2090/NĐ-TEST"));
        JsonNode inForce = getJson("/api/law/search?q=lệ phí môn bài&status=CON_HIEU_LUC", staff());
        for (JsonNode hit : inForce.get("hits")) {
            assertThat(hit.get("node").get("effectiveStatus").asString()).isEqualTo("CON_HIEU_LUC");
        }
        // Snippets mark the matched words.
        JsonNode first = result.get("hits").get(0);
        assertThat(first.get("snippet").asString()).contains("[[");
        assertThat(first.get("matchedBy").asString()).isIn("FULL_TEXT", "BOTH");

        // A document number pulls that document's articles even without matching words.
        JsonNode byNumber = getJson("/api/law/search?q=02/2099", staff());
        assertThat(byNumber.get("total").asInt()).isEqualTo(2);
        for (JsonNode hit : byNumber.get("hits")) {
            assertThat(hit.get("node").get("docNumber").asString()).isEqualTo("02/2099/TT-TEST");
            assertThat(hit.get("matchedBy").asString()).isEqualTo("DOC_NUMBER");
        }

        // Concept query that shares only a few words still surfaces the invoice article through the vector path.
        JsonNode concept = getJson("/api/law/search?q=máy tính tiền hóa đơn điện tử&limit=3", staff());
        assertThat(concept.get("hits").get(0).get("node").get("heading").asString()).isEqualTo("Hóa đơn điện tử khi bán hàng");

        mockMvc.perform(get("/api/law/search?q=  ").header("Authorization", "Bearer " + staff()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("QUERY_REQUIRED"));
    }

    @Test
    void reingestSkipsUnchangedFilesAndEmbedsEveryContentNode() throws Exception {
        mockMvc.perform(post("/api/law/admin/reingest").header("Authorization", "Bearer " + staff()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.errorCode").value("SYSTEM_ADMIN_REQUIRED"));

        MvcResult result = mockMvc.perform(post("/api/law/admin/reingest").header("Authorization", "Bearer " + admin()))
                .andExpect(status().isOk()).andReturn();
        JsonNode summary = json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(summary.get("documentsLoaded").asInt()).isZero();
        assertThat(summary.get("documentsSkipped").asInt()).isEqualTo(3);
        assertThat(summary.get("unresolvedRelations")).hasSize(1);
        assertThat(summary.get("embedded").asInt()).isZero();

        Integer contentNodes = jdbc.queryForObject("SELECT count(*) FROM legal_nodes WHERE content IS NOT NULL", Integer.class);
        Integer embedded = jdbc.queryForObject(
                "SELECT count(*) FROM legal_nodes WHERE embedding IS NOT NULL AND embedding_model = 'stub-bag-of-words'", Integer.class);
        assertThat(embedded).isEqualTo(contentNodes).isEqualTo(11);
        assertThat(document("01/2099/NĐ-TEST").get("sourceVersion").asInt()).isEqualTo(1);
    }
}
