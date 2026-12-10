package com.ragpos.authentication_service.configuration;

import com.ragpos.authentication_service.adapter.in.web.InternalSecretInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Registers MVC interceptors for internal service-to-service endpoints.
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final InternalSecretInterceptor internalSecretInterceptor;

    public WebMvcConfig(InternalSecretInterceptor internalSecretInterceptor) {
        this.internalSecretInterceptor = internalSecretInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(internalSecretInterceptor)
                .addPathPatterns("/internal/**");
    }
}
