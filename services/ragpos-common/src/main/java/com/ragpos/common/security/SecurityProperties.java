package com.ragpos.common.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "ragpos.security")
public class SecurityProperties {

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
}
