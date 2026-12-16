package com.ragpos.customer_service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "CUSTOMER_TEST_JDBC_URL", matches = ".+")
class CustomerApiIntegrationTest extends CustomerDatabaseTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper objectMapper;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID otherTenantId = UUID.randomUUID();
    private final UUID ownerId = UUID.randomUUID();

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM customers WHERE tenant_id IN (?, ?)", tenantId, otherTenantId);
    }

    private String owner() {
        return TestTokens.accessToken(tenantId, ownerId, "OWNER", List.of("customer.manage", "sales.order.create"));
    }

    private String cashier() {
        return TestTokens.accessToken(tenantId, UUID.randomUUID(), "SALES_STAFF", List.of("sales.order.create"));
    }

    private String otherTenantOwner() {
        return TestTokens.accessToken(otherTenantId, UUID.randomUUID(), "OWNER", List.of("customer.manage", "sales.order.create"));
    }

    private JsonNode createCustomer(String token, String body, int expectedStatus) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/customers").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void createsNormalisesAndReadsBackACustomer() throws Exception {
        JsonNode created = createCustomer(owner(),
                "{\"fullName\":\"  Nguyễn   Văn A \",\"phone\":\"090 123-4567\",\"email\":\"A.Nguyen@Example.com\",\"address\":\" 12 Lê Lợi \"}", 201);
        assertThat(created.get("fullName").asString()).isEqualTo("Nguyễn Văn A");
        assertThat(created.get("phone").asString()).isEqualTo("0901234567");
        assertThat(created.get("email").asString()).isEqualTo("a.nguyen@example.com");
        assertThat(created.get("address").asString()).isEqualTo("12 Lê Lợi");
        assertThat(created.get("status").asString()).isEqualTo("ACTIVE");
        UUID id = UUID.fromString(created.get("customerId").asString());
        assertThat(jdbc.queryForObject("SELECT created_by FROM customers WHERE customer_id = ?", UUID.class, id)).isEqualTo(ownerId);

        mockMvc.perform(get("/api/customers/{id}", id).header("Authorization", "Bearer " + cashier()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerId").value(id.toString()))
                .andExpect(jsonPath("$.fullName").value("Nguyễn Văn A"))
                .andExpect(jsonPath("$.phone").value("0901234567"));
    }

    @Test
    void rejectsBlankNameAndInvalidPhoneOrEmail() throws Exception {
        createCustomer(owner(), "{\"fullName\":\"   \"}", 400);
        JsonNode phone = createCustomer(owner(), "{\"fullName\":\"B\",\"phone\":\"12ab\"}", 400);
        assertThat(phone.get("errorCode").asString()).isEqualTo("INVALID_PHONE");
        JsonNode email = createCustomer(owner(), "{\"fullName\":\"B\",\"email\":\"not-an-email\"}", 400);
        assertThat(email.get("errorCode").asString()).isEqualTo("INVALID_EMAIL");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM customers WHERE tenant_id = ?", Integer.class, tenantId)).isZero();
    }

    @Test
    void duplicatePhoneIsRejectedWithinTenantOnly() throws Exception {
        createCustomer(owner(), "{\"fullName\":\"A\",\"phone\":\"0901234567\"}", 201);
        JsonNode dup = createCustomer(owner(), "{\"fullName\":\"B\",\"phone\":\"090.123.4567\"}", 409);
        assertThat(dup.get("errorCode").asString()).isEqualTo("PHONE_EXISTS");

        // two customers without a phone are fine
        createCustomer(owner(), "{\"fullName\":\"C\"}", 201);
        createCustomer(owner(), "{\"fullName\":\"D\",\"phone\":\"\"}", 201);

        // another tenant may reuse the number
        createCustomer(otherTenantOwner(), "{\"fullName\":\"E\",\"phone\":\"0901234567\"}", 201);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM customers WHERE tenant_id IN (?, ?)",
                Integer.class, tenantId, otherTenantId)).isEqualTo(4);
    }

    @Test
    void searchByNamePhoneOrEmailAndExactPhone() throws Exception {
        createCustomer(owner(), "{\"fullName\":\"Trần Thị Hoa\",\"phone\":\"0912000001\",\"email\":\"hoa@example.com\"}", 201);
        createCustomer(owner(), "{\"fullName\":\"Lê Văn Minh\",\"phone\":\"0912000002\"}", 201);
        createCustomer(otherTenantOwner(), "{\"fullName\":\"Hoa khác tenant\",\"phone\":\"0912000001\"}", 201);

        mockMvc.perform(get("/api/customers").param("q", "hoa").header("Authorization", "Bearer " + cashier()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].fullName").value("Trần Thị Hoa"));
        mockMvc.perform(get("/api/customers").param("q", "0912 0000").header("Authorization", "Bearer " + cashier()))
                .andExpect(jsonPath("$.totalItems").value(2));
        mockMvc.perform(get("/api/customers").param("phone", "091-200-0002").header("Authorization", "Bearer " + cashier()))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].fullName").value("Lê Văn Minh"));
        mockMvc.perform(get("/api/customers").param("phone", "0999999999").header("Authorization", "Bearer " + cashier()))
                .andExpect(jsonPath("$.items", hasSize(0)));
        mockMvc.perform(get("/api/customers").header("Authorization", "Bearer " + cashier()))
                .andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[0].fullName").value("Lê Văn Minh"));
    }

    @Test
    void cashierCannotWriteAndOtherTenantSeesNothing() throws Exception {
        JsonNode created = createCustomer(owner(), "{\"fullName\":\"A\",\"phone\":\"0901234567\"}", 201);
        UUID id = UUID.fromString(created.get("customerId").asString());

        createCustomer(cashier(), "{\"fullName\":\"X\"}", 403);
        mockMvc.perform(put("/api/customers/{id}", id).header("Authorization", "Bearer " + cashier())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"fullName\":\"Y\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/customers/{id}", id).header("Authorization", "Bearer " + otherTenantOwner()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("CUSTOMER_NOT_FOUND"));
        mockMvc.perform(put("/api/customers/{id}", id).header("Authorization", "Bearer " + otherTenantOwner())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"fullName\":\"Y\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/customers/{id}", id))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void updatesFieldsChecksPhoneConflictAndDeactivates() throws Exception {
        UUID a = UUID.fromString(createCustomer(owner(), "{\"fullName\":\"A\",\"phone\":\"0901234567\"}", 201).get("customerId").asString());
        createCustomer(owner(), "{\"fullName\":\"B\",\"phone\":\"0907654321\"}", 201);

        mockMvc.perform(put("/api/customers/{id}", a).header("Authorization", "Bearer " + owner())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"0907654321\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("PHONE_EXISTS"));
        // same number as before is not a conflict with itself
        mockMvc.perform(put("/api/customers/{id}", a).header("Authorization", "Bearer " + owner())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"An Nguyễn\",\"phone\":\"090 123 4567\",\"email\":\"\",\"address\":\"Quận 1\",\"status\":\"INACTIVE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("An Nguyễn"))
                .andExpect(jsonPath("$.phone").value("0901234567"))
                .andExpect(jsonPath("$.email").isEmpty())
                .andExpect(jsonPath("$.address").value("Quận 1"))
                .andExpect(jsonPath("$.status").value("INACTIVE"));
        mockMvc.perform(get("/api/customers").param("status", "ACTIVE").header("Authorization", "Bearer " + owner()))
                .andExpect(jsonPath("$.totalItems").value(1));
    }

    @Test
    void internalLookupNeedsTokenAndTenant() throws Exception {
        UUID id = UUID.fromString(createCustomer(owner(), "{\"fullName\":\"A\",\"phone\":\"0901234567\"}", 201).get("customerId").asString());

        mockMvc.perform(get("/internal/customers/{id}", id)
                        .header("X-Internal-Token", TestTokens.INTERNAL_SECRET).header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerId").value(id.toString()))
                .andExpect(jsonPath("$.fullName").value("A"))
                .andExpect(jsonPath("$.phone").value("0901234567"));
        mockMvc.perform(get("/internal/customers/{id}", id)
                        .header("X-Internal-Token", TestTokens.INTERNAL_SECRET).header("X-Tenant-Id", UUID.randomUUID().toString()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/internal/customers/{id}", id).header("X-Internal-Token", "wrong"))
                .andExpect(status().isUnauthorized());
    }
}
