package com.ragpos.inventory_service.configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Configures OpenAPI 3 metadata and shared authentication schemes for inventory-service.
 */
@Configuration
public class OpenApiConfig {

    public static final String COOKIE_AUTH_SCHEME = "cookieAuth";
    public static final String BEARER_AUTH_SCHEME = "bearerAuth";

    @Bean
    public OpenAPI inventoryOpenAPI(@Value("${ragpos.openapi.server-url:/api/inventory}") String serverUrl) {
        return new OpenAPI()
                .info(new Info()
                        .title("RagPOS Inventory Service API")
                        .version("v1")
                        .description("""
                                API quản lý tồn kho, nhập/xuất, kiểm kê, điều chỉnh tồn kho và giữ hàng.
                                Hỗ trợ xác thực qua HttpOnly cookie `ragpos_access_token` hoặc header `Authorization: Bearer <JWT>`."""))
                .servers(List.of(
                        new Server().url(serverUrl).description("Via API Gateway"),
                        new Server().url("/").description("Direct Service")
                ))
                .components(new Components()
                        .addSecuritySchemes(COOKIE_AUTH_SCHEME, new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.COOKIE)
                                .name("ragpos_access_token"))
                        .addSecuritySchemes(BEARER_AUTH_SCHEME, new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(COOKIE_AUTH_SCHEME))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH_SCHEME));
    }
}
