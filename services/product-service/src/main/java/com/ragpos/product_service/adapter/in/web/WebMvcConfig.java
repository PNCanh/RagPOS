package com.ragpos.product_service.adapter.in.web;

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
		registry.addInterceptor(internalServiceAuthInterceptor)
				.addPathPatterns("/internal/**");
	}
}
