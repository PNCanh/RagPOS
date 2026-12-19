package com.ragpos.api_gateway.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Arrays;
import java.util.List;

/**
 * Edge security and CORS configuration properties for api-gateway.
 */
@ConfigurationProperties(prefix = "ragpos.gateway")
public class GatewayProperties {

    private Cors cors = new Cors();

    public Cors getCors() {
        return cors;
    }

    public void setCors(Cors cors) {
        this.cors = cors == null ? new Cors() : cors;
    }

    public List<String> resolvedAllowedOrigins() {
        String raw = cors.getAllowedOrigins();
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .map(origin -> origin.endsWith("/") ? origin.replaceAll("/+$", "") : origin)
                .filter(origin -> !origin.isBlank())
                .distinct()
                .toList();
    }

    public static class Cors {
        private String allowedOrigins = "http://localhost:3000";

        public String getAllowedOrigins() {
            return allowedOrigins;
        }

        public void setAllowedOrigins(String allowedOrigins) {
            this.allowedOrigins = allowedOrigins;
        }
    }
}
