package com.ragpos.common.security;

import com.ragpos.common.web.DomainException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/**
 * Asks authentication-service whether the session behind a locally verified JWT is still active
 * ({@code POST /internal/auth/verify-session}, header {@code X-Internal-Secret}). Fail-closed: a non-2xx answer,
 * {@code valid != true} or an unreachable auth service all reject the request with 401.
 */
public class RemoteSessionVerifier {

    public static final String VERIFY_SESSION_PATH = "/internal/auth/verify-session";
    public static final String AUTH_INTERNAL_SECRET_HEADER = "X-Internal-Secret";

    private static final Logger log = LoggerFactory.getLogger(RemoteSessionVerifier.class);

    /** Request body; field names match authentication-service InternalVerifySessionRequest. */
    record VerifySessionRequest(UUID sessionId, UUID userId, UUID tenantId, Long userAuthVersion, Long tenantAuthVersion) {
    }

    private final RestClient restClient;

    public RemoteSessionVerifier(SecurityProperties properties) {
        String baseUrl = properties.getAuthBaseUrl();
        String secret = properties.resolveAuthInternalSecret();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException(
                    "ragpos.security.auth-base-url must be set when ragpos.security.session-check=remote");
        }
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "ragpos.security.auth-internal-secret (or internal-secret) must be set when ragpos.security.session-check=remote");
        }
        Duration timeout = Duration.ofMillis(properties.getSessionCheckTimeoutMs());
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .baseUrl(baseUrl)
                .defaultHeader(AUTH_INTERNAL_SECRET_HEADER, secret)
                .build();
    }

    /** Throws 401 {@link DomainException} unless authentication-service confirms the session. */
    public void verify(JwtVerifier.VerifiedToken token) {
        AuthenticatedPrincipal principal = token.principal();
        Map<?, ?> body;
        try {
            body = restClient.post()
                    .uri(VERIFY_SESSION_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new VerifySessionRequest(principal.sessionId(), principal.userId(), principal.tenantId(),
                            token.userAuthVersion(), token.tenantAuthVersion()))
                    .retrieve()
                    .body(Map.class);
        } catch (RuntimeException ex) {
            log.warn("Remote session check failed for session {}: {}", principal.sessionId(), ex.getMessage());
            throw DomainException.unauthorized("SESSION_CHECK_FAILED",
                    "Không xác minh được phiên đăng nhập. Vui lòng thử lại hoặc đăng nhập lại.");
        }
        if (body == null || !Boolean.TRUE.equals(body.get("valid"))) {
            throw DomainException.unauthorized("SESSION_REVOKED",
                    "Phiên đăng nhập không còn hiệu lực. Vui lòng đăng nhập lại.");
        }
        if (Boolean.TRUE.equals(body.get("mustChangePassword"))) {
            throw DomainException.forbidden("PASSWORD_CHANGE_REQUIRED",
                    "Tài khoản cần đổi mật khẩu trước khi tiếp tục.");
        }
        if (Boolean.TRUE.equals(body.get("mustSetupPin"))) {
            throw DomainException.forbidden("PIN_SETUP_REQUIRED",
                    "Tài khoản cần thiết lập mã PIN trước khi tiếp tục.");
        }
    }
}
