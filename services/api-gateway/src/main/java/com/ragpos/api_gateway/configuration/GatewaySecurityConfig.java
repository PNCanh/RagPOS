package com.ragpos.api_gateway.configuration;

import com.ragpos.api_gateway.security.AuthSessionVerifyClient;
import com.ragpos.api_gateway.security.CsrfOriginGuardFilter;
import com.ragpos.api_gateway.security.GatewayAuthFilter;
import com.ragpos.api_gateway.security.GatewayJwtValidator;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * Registers gateway CSRF guard, CORS filter, and central JWT/session enforcement filter
 * with explicit execution precedence ahead of Spring Cloud Gateway WebMVC routing.
 */
@Configuration
@EnableConfigurationProperties(GatewayProperties.class)
public class GatewaySecurityConfig {

	@Bean
	public FilterRegistrationBean<CsrfOriginGuardFilter> csrfOriginGuardFilterRegistration(
			GatewayProperties properties,
			ObjectMapper objectMapper
	) {
		FilterRegistrationBean<CsrfOriginGuardFilter> registration = new FilterRegistrationBean<>();
		registration.setFilter(new CsrfOriginGuardFilter(properties, objectMapper));
		registration.addUrlPatterns("/*");
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
		return registration;
	}

	@Bean
	public FilterRegistrationBean<CorsFilter> corsFilterRegistration(GatewayProperties properties) {
		CorsConfiguration config = new CorsConfiguration();
		config.setAllowedOrigins(properties.resolvedAllowedOrigins());
		config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
		config.setAllowedHeaders(List.of("*"));
		config.setAllowCredentials(true);
		config.setMaxAge(3600L);

		UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
		source.registerCorsConfiguration("/**", config);

		FilterRegistrationBean<CorsFilter> registration = new FilterRegistrationBean<>(new CorsFilter(source));
		registration.addUrlPatterns("/*");
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 5);
		return registration;
	}

	@Bean
	public FilterRegistrationBean<GatewayAuthFilter> gatewayAuthFilterRegistration(
			GatewayProperties properties,
			GatewayJwtValidator jwtValidator,
			AuthSessionVerifyClient sessionVerifyClient,
			ObjectMapper objectMapper,
			@Value("${springdoc.api-docs.enabled:true}") boolean openApiEnabled
	) {
		FilterRegistrationBean<GatewayAuthFilter> registration = new FilterRegistrationBean<>();
		registration.setFilter(new GatewayAuthFilter(
				properties,
				jwtValidator,
				sessionVerifyClient,
				objectMapper,
				openApiEnabled
		));
		registration.addUrlPatterns("/*");
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
		return registration;
	}
}
