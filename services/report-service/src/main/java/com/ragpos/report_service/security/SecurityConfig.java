package com.ragpos.report_service.security;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * Stateless security configuration trusting requests authenticated and signed by {@code api-gateway}.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

	@Bean
	public SecurityFilterChain securityFilterChain(
			HttpSecurity http,
			@Value("${ragpos.internal.secret:}") String internalSecret,
			@Value("${springdoc.api-docs.enabled:true}") boolean openApiEnabled,
			ObjectMapper objectMapper
	) throws Exception {
		TrustedGatewayAuthFilter gatewayAuthFilter =
				new TrustedGatewayAuthFilter(internalSecret, openApiEnabled, objectMapper);

		return http
				.csrf(AbstractHttpConfigurer::disable)
				.httpBasic(AbstractHttpConfigurer::disable)
				.formLogin(AbstractHttpConfigurer::disable)
				.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.exceptionHandling(exceptions -> exceptions
						.authenticationEntryPoint((request, response, authException) -> {
							response.setStatus(401);
							response.setCharacterEncoding(StandardCharsets.UTF_8.name());
							response.setContentType("application/json;charset=UTF-8");
							response.getWriter().write(objectMapper.writeValueAsString(new ApiErrorResponse(
									Instant.now(), 401, "UNAUTHORIZED", "Yêu cầu chưa được xác thực.", Map.of()
							)));
						})
						.accessDeniedHandler((request, response, accessDeniedException) -> {
							response.setStatus(403);
							response.setCharacterEncoding(StandardCharsets.UTF_8.name());
							response.setContentType("application/json;charset=UTF-8");
							response.getWriter().write(objectMapper.writeValueAsString(new ApiErrorResponse(
									Instant.now(), 403, "FORBIDDEN", "Bạn không có quyền truy cập tài nguyên này.", Map.of()
							)));
						}))
				.authorizeHttpRequests(auth -> {
					auth.requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll();
					if (openApiEnabled) {
						auth.requestMatchers("/v3/api-docs", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll();
					}
					auth.anyRequest().authenticated();
				})
				.addFilterBefore(gatewayAuthFilter, UsernamePasswordAuthenticationFilter.class)
				.build();
	}
}
