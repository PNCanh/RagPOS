package com.ragpos.common.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

@ConfigurationProperties(prefix = "ragpos.security")
public class SecurityProperties {

    /** How a verified JWT's session is checked against authentication-service. */
    public enum SessionCheck {
        /** Only the JWT signature/issuer/expiry is checked locally. */
        LOCAL,
        /** After local verification, POST {authBaseUrl}/internal/auth/verify-session must answer valid=true. */
        REMOTE
    }

    /**
     * Turns the shared authentication filter, JWT verifier and permission interceptor on. Off by default so a
     * service that only uses other helpers (errors, money, outbox, client factory) starts without JWT_SECRET.
     */
    private boolean enabled = false;
    /**
     * Ant patterns the filter applies to. Empty means every path (except {@link #publicPaths}). Paths outside
     * this list are left to the service's own security.
     */
    private List<String> includePaths = new ArrayList<>();
    /** HS256 secret shared with authentication-service (env JWT_SECRET). */
    private String jwtSecret;
    /** Issuer claim required on access tokens (env JWT_ISSUER). */
    private String jwtIssuer = "ragpos-auth";
    /** Shared secret for service-to-service calls on /internal/** (env INTERNAL_AUTH_SECRET). */
    private String internalSecret = "";
    /** Cookie carrying the access token, as set by authentication-service. */
    private String accessTokenCookie = "ragpos_access_token";
    /** Ant patterns that need no authentication. */
    private List<String> publicPaths = List.of("/actuator/**", "/error");
    /** Session revocation check mode; remote by default. */
    private SessionCheck sessionCheck = SessionCheck.REMOTE;
    /** Base URL of authentication-service, e.g. http://authentication-service:8081 (required when remote). */
    private String authBaseUrl;
    /** Secret sent as X-Internal-Secret to authentication-service; falls back to {@link #internalSecret} when blank. */
    private String authInternalSecret;
    /** Connect and read timeout for the remote session check, in milliseconds. */
    private long sessionCheckTimeoutMs = 2000;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<String> getIncludePaths() {
        return includePaths;
    }

    public void setIncludePaths(List<String> includePaths) {
        this.includePaths = includePaths == null ? new ArrayList<>() : includePaths;
    }

    public String getJwtSecret() {
        return jwtSecret;
    }

    public void setJwtSecret(String jwtSecret) {
        this.jwtSecret = jwtSecret;
    }

    public String getJwtIssuer() {
        return jwtIssuer;
    }

    public void setJwtIssuer(String jwtIssuer) {
        this.jwtIssuer = jwtIssuer;
    }

    public String getInternalSecret() {
        return internalSecret;
    }

    public void setInternalSecret(String internalSecret) {
        this.internalSecret = internalSecret;
    }

    public String getAccessTokenCookie() {
        return accessTokenCookie;
    }

    public void setAccessTokenCookie(String accessTokenCookie) {
        this.accessTokenCookie = accessTokenCookie;
    }

    public List<String> getPublicPaths() {
        return publicPaths;
    }

    public void setPublicPaths(List<String> publicPaths) {
        this.publicPaths = publicPaths;
    }

    public SessionCheck getSessionCheck() {
        return sessionCheck;
    }

    public void setSessionCheck(SessionCheck sessionCheck) {
        this.sessionCheck = sessionCheck;
    }

    public String getAuthBaseUrl() {
        return authBaseUrl;
    }

    public void setAuthBaseUrl(String authBaseUrl) {
        this.authBaseUrl = authBaseUrl;
    }

    public String getAuthInternalSecret() {
        return authInternalSecret;
    }

    public void setAuthInternalSecret(String authInternalSecret) {
        this.authInternalSecret = authInternalSecret;
    }

    /** The secret actually sent to authentication-service. */
    public String resolveAuthInternalSecret() {
        return authInternalSecret == null || authInternalSecret.isBlank() ? internalSecret : authInternalSecret;
    }

    public long getSessionCheckTimeoutMs() {
        return sessionCheckTimeoutMs;
    }

    public void setSessionCheckTimeoutMs(long sessionCheckTimeoutMs) {
        this.sessionCheckTimeoutMs = sessionCheckTimeoutMs;
    }
}
