package com.ragpos.inventory_service.adapter.in.web;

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
		// Reservations are guarded by the ragpos-common shared-secret filter (design 06 §6), not the credential map.
		registry.addInterceptor(internalServiceAuthInterceptor).addPathPatterns("/internal/**")
				.excludePathPatterns("/internal/inventory/reservations/**");
	}
}
