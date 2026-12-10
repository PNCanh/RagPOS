package com.ragpos.authentication_service.configuration;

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
 * Configures OpenAPI 3 metadata and shared authentication schemes for authentication-service.
 */
@Configuration
public class OpenApiConfig {

    public static final String COOKIE_AUTH_SCHEME = "cookieAuth";
    public static final String BEARER_AUTH_SCHEME = "bearerAuth";

    @Bean
    public OpenAPI authenticationOpenAPI(@Value("${ragpos.openapi.server-url:/}") String serverUrl) {
        return new OpenAPI()
                .info(new Info()
                        .title("RagPOS Authentication & RBAC API")
                        .version("v1")
                        .description("""
                                API xác thực, quản lý phiên HttpOnly Cookie (`ragpos_access_token`, `ragpos_refresh_token`), \
                                Quick PIN POS, khôi phục mật khẩu OTP, quản trị nhân sự hộ kinh doanh (ALLOW/DENY permissions) \
                                và quản trị hệ thống (SYSTEM_ADMIN).
                                Hỗ trợ xác thực qua HttpOnly cookie `ragpos_access_token` hoặc header `Authorization: Bearer <JWT>`.
                                Chuẩn lỗi trả về sử dụng `ApiErrorResponse` (`timestamp`, `status`, `code`, `message`, `fieldErrors`)."""))
                .servers(List.of(new Server().url(serverUrl).description("Default Server")))
                .components(new Components()
                        .addSecuritySchemes(COOKIE_AUTH_SCHEME, new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.COOKIE)
                                .name("ragpos_access_token")
                                .description("HttpOnly JWT access token cookie được thiết lập sau khi đăng nhập."))
                        .addSecuritySchemes(BEARER_AUTH_SCHEME, new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("JWT access token tùy chọn qua header Authorization: Bearer <token>.")))
                .addSecurityItem(new SecurityRequirement().addList(COOKIE_AUTH_SCHEME))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH_SCHEME));
    }
}
