package com.ragpos.product_service;

import com.ragpos.common.web.DomainException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ProductApiIntegrationTest extends ProductDatabaseTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper objectMapper;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID ownerId = UUID.randomUUID();

    @BeforeEach
    void cleanUp() {
        inventory.reset();
        jdbc.update("DELETE FROM products");
        jdbc.update("DELETE FROM categories");
    }

    private String owner() {
        return TestTokens.accessToken(tenantId, ownerId, "OWNER", List.of("product.manage", "inventory.read"));
    }

    private String cashier() {
        return TestTokens.accessToken(tenantId, UUID.randomUUID(), "SALES_STAFF", List.of("sales.order.create"));
    }

    private UUID createProduct(String sku, String name, String barcode) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "sku", sku, "productName", name, "barcode", barcode == null ? "" : barcode,
                "unitCode", " Cái ", "quantityScale", 0, "sellingPrice", 15000));
        MvcResult result = mockMvc.perform(post("/api/products").header("Authorization", "Bearer " + owner())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return UUID.fromString(json.get("productId").asString());
    }

    @Test
    void createsProductNormalisesCodesAndInitialisesInventory() throws Exception {
        UUID id = createProduct(" sku-001 ", "  Coca   Cola ", "893 123");

        assertThat(inventory.calls).hasSize(1);
        var call = inventory.calls.getFirst();
        assertThat(call.tenantId()).isEqualTo(tenantId);
        assertThat(call.actorUserId()).isEqualTo(ownerId);
        assertThat(call.productId()).isEqualTo(id);
        assertThat(call.unitCode()).isEqualTo("cái");
        assertThat(call.quantityScale()).isZero();

        mockMvc.perform(get("/api/products/{id}", id).header("Authorization", "Bearer " + cashier()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sku").value("SKU-001"))
                .andExpect(jsonPath("$.barcode").value("893 123"))
                .andExpect(jsonPath("$.productName").value("Coca Cola"))
                .andExpect(jsonPath("$.unitCode").value("cái"))
                .andExpect(jsonPath("$.sellingPrice").value(closeTo(15000, 0.001)))
                .andExpect(jsonPath("$.currency").value("VND"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void duplicateSkuOrBarcodeIsRejectedWithinTenantOnly() throws Exception {
        createProduct("SKU-001", "A", "111");

        mockMvc.perform(post("/api/products").header("Authorization", "Bearer " + owner())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"sku-001\",\"productName\":\"B\",\"unitCode\":\"cai\",\"quantityScale\":0,\"sellingPrice\":1}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SKU_EXISTS"));
        mockMvc.perform(post("/api/products").header("Authorization", "Bearer " + owner())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-002\",\"barcode\":\"111\",\"productName\":\"B\",\"unitCode\":\"cai\",\"quantityScale\":0,\"sellingPrice\":1}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("BARCODE_EXISTS"));

        // another tenant may reuse the same SKU
        UUID otherTenant = UUID.randomUUID();
        mockMvc.perform(post("/api/products")
                        .header("Authorization", "Bearer " + TestTokens.accessToken(otherTenant, UUID.randomUUID(), "OWNER", List.of("product.manage")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-001\",\"productName\":\"C\",\"unitCode\":\"cai\",\"quantityScale\":0,\"sellingPrice\":1}"))
                .andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM products", Integer.class)).isEqualTo(2);
        assertThat(inventory.calls).hasSize(2);
    }

    @Test
    void inventoryFailureRollsBackProductCreation() throws Exception {
        inventory.failWith = DomainException.serviceUnavailable("INVENTORY_UNAVAILABLE", "Kho không phản hồi.");
        mockMvc.perform(post("/api/products").header("Authorization", "Bearer " + owner())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-009\",\"productName\":\"X\",\"unitCode\":\"cai\",\"quantityScale\":0,\"sellingPrice\":1}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("INVENTORY_UNAVAILABLE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM products", Integer.class)).isZero();
    }

    @Test
    void searchByNameSkuBarcodeAndCashierCannotWrite() throws Exception {
        createProduct("SKU-001", "Nước suối Lavie", "8934588");
        createProduct("SKU-002", "Mì Hảo Hảo", null);

        mockMvc.perform(get("/api/products").param("q", "hảo").header("Authorization", "Bearer " + cashier()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].sku").value("SKU-002"));
        mockMvc.perform(get("/api/products").param("q", "8934").header("Authorization", "Bearer " + cashier()))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].sku").value("SKU-001"));
        mockMvc.perform(get("/api/products").param("q", "sku-00").header("Authorization", "Bearer " + cashier()))
                .andExpect(jsonPath("$.totalItems").value(2));

        mockMvc.perform(post("/api/categories").header("Authorization", "Bearer " + cashier())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"categoryName\":\"Đồ uống\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/products").header("Authorization", "Bearer " + cashier())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-003\",\"productName\":\"X\",\"unitCode\":\"cai\",\"quantityScale\":0,\"sellingPrice\":1}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void categoriesAndProductUpdatesKeepUnitFixedAndAllowDiscontinue() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/categories").header("Authorization", "Bearer " + owner())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"categoryName\":\" Đồ uống \"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID categoryId = UUID.fromString(objectMapper.readTree(created.getResponse().getContentAsString()).get("categoryId").asString());
        mockMvc.perform(post("/api/categories").header("Authorization", "Bearer " + owner())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"categoryName\":\"đồ uống\"}"))
                .andExpect(status().isConflict());

        UUID id = createProduct("SKU-001", "Coca", null);
        mockMvc.perform(put("/api/products/{id}", id).header("Authorization", "Bearer " + owner())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":\"" + categoryId + "\",\"sellingPrice\":12000.5,\"status\":\"DISCONTINUED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryName").value("Đồ uống"))
                .andExpect(jsonPath("$.sellingPrice").value(closeTo(12000.5, 0.001)))
                .andExpect(jsonPath("$.status").value("DISCONTINUED"))
                .andExpect(jsonPath("$.unitCode").value("cái"));

        mockMvc.perform(get("/api/products").param("status", "ACTIVE").header("Authorization", "Bearer " + owner()))
                .andExpect(jsonPath("$.totalItems").value(0));

        // internal batch lookup
        mockMvc.perform(get("/internal/products/batch").param("ids", id.toString())
                        .header("X-Internal-Token", TestTokens.INTERNAL_SECRET).header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].sku").value("SKU-001"));
        mockMvc.perform(get("/internal/products/batch").param("ids", id.toString()))
                .andExpect(status().isUnauthorized());
    }
}
