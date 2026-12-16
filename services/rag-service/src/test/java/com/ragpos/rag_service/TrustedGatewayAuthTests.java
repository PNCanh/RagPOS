package com.ragpos.rag_service;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ragpos.rag_service.security.GatewayAuthenticatedUser;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
		"spring.datasource.url=jdbc:h2:mem:rag_security_test;DB_CLOSE_DELAY=-1",
		"spring.datasource.username=sa",
		"spring.datasource.password=",
		"management.endpoint.health.group.readiness.include=readinessState,db",
		"management.health.neo4j.enabled=false",
		"spring.neo4j.uri=neo4j://localhost:7687",
		"spring.neo4j.authentication.username=neo4j",
		"spring.neo4j.authentication.password=test-password",
		"spring.autoconfigure.exclude=org.springframework.ai.vectorstore.neo4j.autoconfigure.Neo4jVectorStoreAutoConfiguration",
		"ragpos.internal.secret=test-rag-gateway-secret",
		"springdoc.api-docs.enabled=true"
})
@Import(TrustedGatewayAuthTests.TestSecuredEndpointsConfig.class)
class TrustedGatewayAuthTests {

	private static final String GATEWAY_SECRET = "test-rag-gateway-secret";
	private static final UUID USER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
	private static final UUID TENANT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
	private static final UUID SESSION_ID = UUID.fromString("33333333-3333-3333-3333-333333333333");

	@Autowired
	private WebApplicationContext webApplicationContext;

	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		this.mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();
	}

	@Test
	void rejectsMissingOrWrongGatewaySecretAndMissingIdentityHeaders() throws Exception {
		mockMvc.perform(get("/api/law/test-whoami"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		mockMvc.perform(get("/api/law/test-whoami")
						.header("X-Gateway-Secret", "wrong-secret")
						.header("X-User-Id", USER_ID.toString())
						.header("X-User-Role", "OWNER"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

		mockMvc.perform(get("/api/law/test-whoami")
						.header("X-Gateway-Secret", GATEWAY_SECRET))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
	}

	@Test
	void populatesSecurityContextAndEnforcesPreAuthorizePermissions() throws Exception {
		mockMvc.perform(get("/api/law/test-whoami")
						.header("X-Gateway-Secret", GATEWAY_SECRET)
						.header("X-User-Id", USER_ID.toString())
						.header("X-Tenant-Id", TENANT_ID.toString())
						.header("X-Session-Id", SESSION_ID.toString())
						.header("X-User-Role", "OWNER")
						.header("X-User-Permissions", "law.access"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.userId").value(USER_ID.toString()))
				.andExpect(jsonPath("$.tenantId").value(TENANT_ID.toString()))
				.andExpect(jsonPath("$.sessionId").value(SESSION_ID.toString()))
				.andExpect(jsonPath("$.role").value("OWNER"))
				.andExpect(jsonPath("$.authorities[0]").exists());

		mockMvc.perform(get("/api/law/test-permission")
						.header("X-Gateway-Secret", GATEWAY_SECRET)
						.header("X-User-Id", USER_ID.toString())
						.header("X-User-Role", "OWNER")
						.header("X-User-Permissions", "law.access"))
				.andExpect(status().isOk());

		mockMvc.perform(get("/api/law/test-permission")
						.header("X-Gateway-Secret", GATEWAY_SECRET)
						.header("X-User-Id", USER_ID.toString())
						.header("X-User-Role", "WAREHOUSE_STAFF")
						.header("X-User-Permissions", "inventory.view"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.code").value("FORBIDDEN"));
	}

	@Test
	void allowsActuatorAndOpenApiWhenEnabled() throws Exception {
		mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
		mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
	}

	@TestConfiguration
	static class TestSecuredEndpointsConfig {

		@RestController
		static class TestRagSecurityController {

			@GetMapping("/api/law/test-whoami")
			Map<String, Object> whoami(Authentication authentication) {
				GatewayAuthenticatedUser user = (GatewayAuthenticatedUser) authentication.getPrincipal();
				List<String> authorities = authentication.getAuthorities().stream()
						.map(GrantedAuthority::getAuthority)
						.toList();
				return Map.of(
						"userId", user.userId().toString(),
						"tenantId", user.tenantId() == null ? "" : user.tenantId().toString(),
						"sessionId", user.sessionId() == null ? "" : user.sessionId().toString(),
						"role", user.role(),
						"authorities", authorities
				);
			}

			@GetMapping("/api/law/test-permission")
			@PreAuthorize("hasAuthority('law.access')")
			Map<String, String> securedByPermission() {
				return Map.of("status", "ok");
			}
		}
	}
}
