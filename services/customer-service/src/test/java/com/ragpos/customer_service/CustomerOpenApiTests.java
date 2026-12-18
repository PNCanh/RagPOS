package com.ragpos.customer_service;

import com.ragpos.customer_service.adapter.out.persistence.repository.CustomerRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class CustomerOpenApiTests {

    @MockitoBean
    CustomerRepository customers;

    @Autowired
    MockMvc mockMvc;

    @Test
    void publicSpecDescribesCustomerEndpointsAndAuthentication() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi", startsWith("3.")))
                .andExpect(jsonPath("$.info.title").value("Customer Service API"))
                .andExpect(jsonPath("$.paths['/api/customers'].get.parameters[*].name",
                        containsInAnyOrder("q", "phone", "status", "page", "size")))
                .andExpect(jsonPath("$.paths['/api/customers'].post").exists())
                .andExpect(jsonPath("$.paths['/api/customers/{customerId}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/customers/{customerId}'].put").exists())
                .andExpect(jsonPath("$.paths['/internal/customers/{customerId}']").doesNotExist())
                .andExpect(jsonPath("$.components.securitySchemes.cookieAuth.name").value("ragpos_access_token"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"));
    }
}
