package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.common.security.AuthenticationFilter;
import com.ragpos.common.security.SecurityProperties;
import com.ragpos.common.security.JwtVerifier;
import com.ragpos.common.security.RemoteSessionVerifier;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import tools.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

	private final InternalServiceAuthInterceptor internalServiceAuthInterceptor;

	public WebMvcConfig(InternalServiceAuthInterceptor internalServiceAuthInterceptor) {
		this.internalServiceAuthInterceptor = internalServiceAuthInterceptor;
	}

	@Override
	public void addInterceptors(InterceptorRegistry registry) {
		registry.addInterceptor(internalServiceAuthInterceptor).addPathPatterns("/internal/**");
	}

	@Bean
	@ConditionalOnProperty(name = "ragpos.security.enabled", havingValue = "true")
	FilterRegistrationBean<AuthenticationFilter> reservationAuthenticationFilter(SecurityProperties properties,
			JwtVerifier jwt, ObjectMapper mapper, ObjectProvider<RemoteSessionVerifier> remote) {
		var scoped = new SecurityProperties();
		scoped.setIncludePaths(java.util.List.of("/internal/inventory/reservations/**"));
		scoped.setInternalSecret(properties.getInternalSecret());
		AuthenticationFilter filter = new AuthenticationFilter(scoped, jwt, mapper, remote.getIfAvailable()) {
			@Override
			protected boolean shouldNotFilter(HttpServletRequest request) {
				String path = request.getServletPath();
				if (path.isEmpty()) path = request.getRequestURI();
				return (path.equals("/internal/inventory/reservations") || path.startsWith("/internal/inventory/reservations/"))
						&& request.getHeader(INTERNAL_TOKEN_HEADER) == null
						&& request.getHeader("X-Internal-Service-Credential") != null;
			}
		};
		var registration = new FilterRegistrationBean<>(filter);
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
		registration.addUrlPatterns("/*");
		return registration;
	}
}
