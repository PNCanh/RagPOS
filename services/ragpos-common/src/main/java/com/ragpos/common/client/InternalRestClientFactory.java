package com.ragpos.common.client;

import com.ragpos.common.security.AuthenticationFilter;
import com.ragpos.common.security.SecurityProperties;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;

/**
 * Builds RestClients for service-to-service calls: short timeouts, the shared internal token and the
 * calling service's name. Callers add X-Tenant-Id / X-Actor-User-Id per request via {@link #tenantHeaders}.
 */
public class InternalRestClientFactory {

    private final SecurityProperties securityProperties;
    private final String sourceService;
    private final Duration connectTimeout;
    private final Duration readTimeout;

    public InternalRestClientFactory(SecurityProperties securityProperties, String sourceService,
                                     Duration connectTimeout, Duration readTimeout) {
        this.securityProperties = securityProperties;
        this.sourceService = sourceService;
        this.connectTimeout = connectTimeout;
        this.readTimeout = readTimeout;
    }

    public RestClient forBaseUrl(String baseUrl) {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);
        RestClient.Builder builder = RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader(AuthenticationFilter.INTERNAL_TOKEN_HEADER, nullToEmpty(securityProperties.getInternalSecret()))
                .defaultHeader(AuthenticationFilter.SOURCE_SERVICE_HEADER, nullToEmpty(sourceService));
        if (baseUrl != null && !baseUrl.isBlank()) {
            builder.baseUrl(baseUrl);
        }
        return builder.build();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /** Header name/value pairs a caller sets for one request so the callee knows the tenant and acting user. */
    public static String[] tenantHeaders(UUID tenantId, UUID actorUserId) {
        return new String[] {
                AuthenticationFilter.TENANT_HEADER, tenantId == null ? "" : tenantId.toString(),
                AuthenticationFilter.ACTOR_HEADER, actorUserId == null ? "" : actorUserId.toString()
        };
    }
}
