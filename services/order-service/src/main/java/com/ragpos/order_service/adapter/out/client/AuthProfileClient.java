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
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                || authorization.substring(7).isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "A bearer access token is required");
        }

        Profile profile;
        try {
            profile = auth.get().uri("/api/auth/me")
                    .header(HttpHeaders.AUTHORIZATION, authorization)
                    .retrieve()
                    .onStatus(status -> status.is3xxRedirection(), (request, response) -> {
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

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Profile(UUID userId, UUID tenantId, Set<String> permissions,
                          boolean mustChangePassword, boolean mustSetupPin) {

        public boolean allows(String permission) {
            return permissions != null && permissions.contains(permission);
        }
    }
}
