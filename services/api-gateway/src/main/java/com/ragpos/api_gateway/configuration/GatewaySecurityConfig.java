package com.ragpos.api_gateway.configuration;

import com.ragpos.api_gateway.security.CsrfOriginGuardFilter;
import com.ragpos.api_gateway.security.GatewayEdgeSecurityFilter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * Registers edge security filters in order: CSRF origin guard -> CORS -> internal header strip & /internal block.
 */
@Configuration
@EnableConfigurationProperties(GatewayProperties.class)
public class GatewaySecurityConfig {

    @Bean
    public FilterRegistrationBean<CsrfOriginGuardFilter> csrfOriginGuardFilter(
            GatewayProperties properties,
            ObjectMapper objectMapper
    ) {
        FilterRegistrationBean<CsrfOriginGuardFilter> registration =
                new FilterRegistrationBean<>(new CsrfOriginGuardFilter(properties, objectMapper));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.addUrlPatterns("/*");
        return registration;
    }

    @Bean
    public FilterRegistrationBean<CorsFilter> corsFilter(GatewayProperties properties) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(properties.resolvedAllowedOrigins());
        config.setAllowCredentials(true);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);

        FilterRegistrationBean<CorsFilter> registration = new FilterRegistrationBean<>(new CorsFilter(source));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 5);
        registration.addUrlPatterns("/*");
        return registration;
    }

    @Bean
    public FilterRegistrationBean<GatewayEdgeSecurityFilter> gatewayEdgeSecurityFilter(ObjectMapper objectMapper) {
        FilterRegistrationBean<GatewayEdgeSecurityFilter> registration =
                new FilterRegistrationBean<>(new GatewayEdgeSecurityFilter(objectMapper));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        registration.addUrlPatterns("/*");
        return registration;
    }
}
