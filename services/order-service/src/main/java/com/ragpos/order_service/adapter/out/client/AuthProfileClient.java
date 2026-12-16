package com.ragpos.order_service.adapter.out.client;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

@Component
public class AuthProfileClient {

    public static final String ACCESS_TOKEN_COOKIE = "ragpos_access_token";
    private static final String BEARER_PREFIX = "Bearer ";

    private final RestClient auth;

    public AuthProfileClient(@Value("${AUTHENTICATION_SERVICE_URL:http://localhost:8081}") String baseUrl) {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(http);
        requests.setReadTimeout(Duration.ofSeconds(3));
        auth = RestClient.builder().baseUrl(baseUrl).requestFactory(requests).build();
    }

    public Profile authenticate(String authorization) {
        return authenticate(authorization, null);
    }

    public Profile authenticate(String authorization, String cookie) {
        String accessCookie = extractAccessTokenCookie(cookie);
        String bearerHeader = extractValidBearerHeader(authorization);
        if (accessCookie == null && bearerHeader == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "A bearer access token or session cookie is required");
        }

        Profile profile;
        try {
            var request = auth.get().uri("/api/auth/me");
            if (accessCookie != null) {
                request = request.header(HttpHeaders.COOKIE, ACCESS_TOKEN_COOKIE + "=" + accessCookie);
            }
            if (bearerHeader != null) {
                request = request.header(HttpHeaders.AUTHORIZATION, bearerHeader);
            }
            profile = request.retrieve()
                    .onStatus(status -> status.is3xxRedirection(), (req, response) -> {
                        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Authentication service unavailable");
                    })
                    .body(Profile.class);
        } catch (RestClientResponseException exception) {
            if (exception.getStatusCode().value() == 401) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired session");
            }
            if (exception.getStatusCode().value() == 403) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Session is not allowed to access Sales");
            }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Authentication service unavailable");
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Authentication service unavailable");
        }

        if (profile == null || profile.userId() == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Invalid authentication response");
        }
        if (profile.tenantId() == null || profile.mustChangePassword() || profile.mustSetupPin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "An active tenant session is required");
        }
        return profile;
    }

    private static String extractValidBearerHeader(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return null;
        }
        String token = authorization.substring(BEARER_PREFIX.length()).trim();
        if (token.isEmpty() || hasControlChars(token)) {
            return null;
        }
        return BEARER_PREFIX + token;
    }

    private static String extractAccessTokenCookie(String cookieHeader) {
        if (cookieHeader == null || cookieHeader.isBlank()) {
            return null;
        }
        for (String part : cookieHeader.split(";")) {
            int separator = part.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            if (ACCESS_TOKEN_COOKIE.equals(part.substring(0, separator).trim())) {
                String value = part.substring(separator + 1).trim();
                if (!value.isEmpty() && !hasControlChars(value)) {
                    return value;
                }
            }
        }
        return null;
    }

    private static boolean hasControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch <= 0x1F || ch == 0x7F) {
                return true;
            }
        }
        return false;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Profile(UUID userId, UUID tenantId, Set<String> permissions,
                          boolean mustChangePassword, boolean mustSetupPin) {

        public boolean allows(String permission) {
            return permissions != null && permissions.contains(permission);
        }
    }
}
