package com.ragpos.api_gateway;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "ragpos.gateway.jwt.secret=test-only-gateway-jwt-secret-key-at-least-32-bytes!",
        "ragpos.gateway.internal.secret=test-internal-secret"
})
class GatewayOpenApiTests {

    @Autowired
    private WebApplicationContext webApplicationContext;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
    }

    @Test
    void swaggerConfigListsAllBackendServices() throws Exception {
        mockMvc.perform(get("/v3/api-docs/swagger-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.urls", hasSize(6)))
                .andExpect(jsonPath("$.urls[*].url", containsInAnyOrder(
                        "/api-docs/authentication-service",
                        "/api-docs/product-service",
                        "/api-docs/inventory-service",
                        "/api-docs/order-service",
                        "/api-docs/rag-service",
                        "/api-docs/report-service"
                )));
    }

    @Test
    void swaggerUiIndexLoads() throws Exception {
        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk());
    }
}
