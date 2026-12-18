package com.ragpos.common.security;

import com.ragpos.common.web.DomainException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class AuthenticationFilterTest {

    private static final String JWT_SECRET = "test-only-jwt-secret-key-at-least-32-bytes-long";
    private static final String INTERNAL_SECRET = "test-internal-secret";

    private SecurityProperties properties(List<String> includePaths, String internalSecret) {
        SecurityProperties props = new SecurityProperties();
        props.setEnabled(true);
        props.setJwtSecret(JWT_SECRET);
        props.setInternalSecret(internalSecret);
        props.setIncludePaths(includePaths);
        return props;
    }

    private AuthenticationFilter filter(SecurityProperties props, RemoteSessionVerifier remote) {
        return new AuthenticationFilter(props, new JwtVerifier(props), JsonMapper.builder().build(), remote);
    }

    private static String validToken() {
        return Jwts.builder()
                .issuer("ragpos-auth")
                .subject("u")
                .issuedAt(Date.from(Instant.now()))
                .expiration(Date.from(Instant.now().plusSeconds(60)))
                .claim("user_id", UUID.randomUUID().toString())
                .claim("tenant_id", UUID.randomUUID().toString())
                .claim("role", "OWNER")
                .claim("permissions", List.of("sales.order.create"))
                .claim("sid", UUID.randomUUID().toString())
                .claim("user_auth_version", 3)
                .claim("tenant_auth_version", 7)
                .signWith(Keys.hmacShaKeyFor(JWT_SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
                .compact();
    }

    private record Result(MockHttpServletResponse response, MockFilterChain chain, MockHttpServletRequest request) {
        boolean passed() {
            return chain.getRequest() != null;
        }
    }

    private Result run(AuthenticationFilter filter, MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return new Result(response, chain, request);
    }

    private static MockHttpServletRequest get(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setRequestURI(path);
        return request;
    }

    @Test
    void nonCanonicalInternalPathsNeverReachUnprotectedHandlers() throws Exception {
        for (String path : List.of("/internal;v=1/events", "/%69nternal/events")) {
            MockHttpServletRequest request = get(path);
            request.addHeader("Authorization", "Bearer " + validToken());
            Result result = run(filter(properties(List.of("/internal/**"), INTERNAL_SECRET), null), request);
            assertThat(result.passed()).isFalse();
            assertThat(result.response().getStatus()).isIn(400, 401);
        }
    }

    @Test
    void skipsPathsOutsideIncludePaths() throws Exception {
        Result result = run(filter(properties(List.of("/api/new/**"), INTERNAL_SECRET), null), get("/api/legacy/items"));

        assertThat(result.passed()).isTrue();
        assertThat(result.request().getAttribute(AuthenticatedPrincipal.REQUEST_ATTRIBUTE)).isNull();
    }

    @Test
    void includedPathWithoutTokenIs401() throws Exception {
        Result result = run(filter(properties(List.of("/api/new/**"), INTERNAL_SECRET), null), get("/api/new/items"));

        assertThat(result.passed()).isFalse();
        assertThat(result.response().getStatus()).isEqualTo(401);
        assertThat(result.response().getContentAsString()).contains("INVALID_TOKEN");
    }

    @Test
    void emptyIncludePathsCoversEveryNonPublicPath() throws Exception {
        AuthenticationFilter filter = filter(properties(List.of(), INTERNAL_SECRET), null);

        assertThat(run(filter, get("/api/anything")).response().getStatus()).isEqualTo(401);
        assertThat(run(filter, get("/actuator/health")).passed()).isTrue();
    }

    @Test
    void badJwtIs401() throws Exception {
        MockHttpServletRequest request = get("/api/new/items");
        request.addHeader("Authorization", "Bearer not-a-jwt");

        Result result = run(filter(properties(List.of(), INTERNAL_SECRET), null), request);

        assertThat(result.passed()).isFalse();
        assertThat(result.response().getStatus()).isEqualTo(401);
    }

    @Test
    void validJwtPassesAndSetsPrincipal() throws Exception {
        MockHttpServletRequest request = get("/api/new/items");
        request.addHeader("Authorization", "Bearer " + validToken());

        Result result = run(filter(properties(List.of(), INTERNAL_SECRET), null), request);

        assertThat(result.passed()).isTrue();
        AuthenticatedPrincipal principal =
                (AuthenticatedPrincipal) result.request().getAttribute(AuthenticatedPrincipal.REQUEST_ATTRIBUTE);
        assertThat(principal.role()).isEqualTo("OWNER");
        assertThat(principal.internal()).isFalse();
    }

    @Test
    void remoteSessionInvalidIs401() throws Exception {
        RemoteSessionVerifier remote = mock(RemoteSessionVerifier.class);
        doThrow(DomainException.unauthorized("SESSION_REVOKED", "revoked")).when(remote).verify(any());
        MockHttpServletRequest request = get("/api/new/items");
        request.addHeader("Authorization", "Bearer " + validToken());

        Result result = run(filter(properties(List.of(), INTERNAL_SECRET), remote), request);

        assertThat(result.passed()).isFalse();
        assertThat(result.response().getStatus()).isEqualTo(401);
        assertThat(result.response().getContentAsString()).contains("SESSION_REVOKED");
    }

    @Test
    void remoteSessionValidPassesAndReceivesAuthVersions() throws Exception {
        RemoteSessionVerifier remote = mock(RemoteSessionVerifier.class);
        MockHttpServletRequest request = get("/api/new/items");
        request.addHeader("Authorization", "Bearer " + validToken());

        Result result = run(filter(properties(List.of(), INTERNAL_SECRET), remote), request);

        assertThat(result.passed()).isTrue();
        verify(remote).verify(org.mockito.ArgumentMatchers.argThat(token ->
                token.userAuthVersion() == 3L && Long.valueOf(7L).equals(token.tenantAuthVersion())));
    }

    @Test
    void badJwtNeverReachesRemoteCheck() throws Exception {
        RemoteSessionVerifier remote = mock(RemoteSessionVerifier.class);
        MockHttpServletRequest request = get("/api/new/items");
        request.addHeader("Authorization", "Bearer garbage");

        run(filter(properties(List.of(), INTERNAL_SECRET), remote), request);

        verify(remote, never()).verify(any());
    }

    @Test
    void internalCallWithoutOrWithWrongSecretIs401() throws Exception {
        AuthenticationFilter filter = filter(properties(List.of(), INTERNAL_SECRET), null);

        Result missing = run(filter, get("/internal/things/1"));
        assertThat(missing.passed()).isFalse();
        assertThat(missing.response().getStatus()).isEqualTo(401);
        assertThat(missing.response().getContentAsString()).contains("INVALID_INTERNAL_TOKEN");

        MockHttpServletRequest wrong = get("/internal/things/1");
        wrong.addHeader(AuthenticationFilter.INTERNAL_TOKEN_HEADER, "wrong-secret");
        assertThat(run(filter, wrong).response().getStatus()).isEqualTo(401);
    }

    @Test
    void internalCallWithCorrectSecretPassesWithTenantAndActor() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        MockHttpServletRequest request = get("/internal/things/1");
        request.addHeader(AuthenticationFilter.INTERNAL_TOKEN_HEADER, INTERNAL_SECRET);
        request.addHeader(AuthenticationFilter.TENANT_HEADER, tenantId.toString());
        request.addHeader(AuthenticationFilter.ACTOR_HEADER, actorId.toString());
        request.addHeader(AuthenticationFilter.SOURCE_SERVICE_HEADER, "order-service");

        Result result = run(filter(properties(List.of(), INTERNAL_SECRET), null), request);

        assertThat(result.passed()).isTrue();
        AuthenticatedPrincipal principal =
                (AuthenticatedPrincipal) result.request().getAttribute(AuthenticatedPrincipal.REQUEST_ATTRIBUTE);
        assertThat(principal.internal()).isTrue();
        assertThat(principal.tenantId()).isEqualTo(tenantId);
        assertThat(principal.userId()).isEqualTo(actorId);
        assertThat(principal.sourceService()).isEqualTo("order-service");
    }

    @Test
    void emptyInternalSecretRejectsEveryInternalCall() throws Exception {
        AuthenticationFilter filter = filter(properties(List.of(), ""), null);
        MockHttpServletRequest request = get("/internal/things/1");
        request.addHeader(AuthenticationFilter.INTERNAL_TOKEN_HEADER, "");

        Result result = run(filter, request);

        assertThat(result.passed()).isFalse();
        assertThat(result.response().getStatus()).isEqualTo(401);
    }
}
