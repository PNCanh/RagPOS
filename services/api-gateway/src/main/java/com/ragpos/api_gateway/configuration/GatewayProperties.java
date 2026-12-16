package com.ragpos.api_gateway.configuration;

import java.util.Arrays;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties governing API Gateway authentication, internal verification, and CORS.
 */
@ConfigurationProperties(prefix = "ragpos.gateway")
public class GatewayProperties {

	private Auth auth = new Auth();
	private Jwt jwt = new Jwt();
	private Internal internal = new Internal();
	private Cors cors = new Cors();
	private String authServiceUrl = "http://localhost:8081";

	public Auth getAuth() {
		return auth;
	}

	public void setAuth(Auth auth) {
		this.auth = auth;
	}

	public Jwt getJwt() {
		return jwt;
	}

	public void setJwt(Jwt jwt) {
		this.jwt = jwt;
	}

	public Internal getInternal() {
		return internal;
	}

	public void setInternal(Internal internal) {
		this.internal = internal;
	}

	public Cors getCors() {
		return cors;
	}

	public void setCors(Cors cors) {
		this.cors = cors;
	}

	public String getAuthServiceUrl() {
		return authServiceUrl;
	}

	public void setAuthServiceUrl(String authServiceUrl) {
		this.authServiceUrl = authServiceUrl;
	}

	public List<String> resolvedAllowedOrigins() {
		if (cors.allowedOrigins == null || cors.allowedOrigins.isBlank()) {
			return List.of();
		}
		return Arrays.stream(cors.allowedOrigins.split(","))
				.map(String::trim)
				.map(GatewayProperties::stripTrailingSlash)
				.filter(origin -> !origin.isBlank())
				.toList();
	}

	private static String stripTrailingSlash(String origin) {
		int end = origin.length();
		while (end > 0 && origin.charAt(end - 1) == '/') {
			end--;
		}
		return origin.substring(0, end);
	}

	public static class Auth {
		private boolean enabled = true;

		public boolean isEnabled() {
			return enabled;
		}

		public void setEnabled(boolean enabled) {
			this.enabled = enabled;
		}
	}

	public static class Jwt {
		private String secret = "";
		private String issuer = "ragpos-auth";

		public String getSecret() {
			return secret;
		}

		public void setSecret(String secret) {
			this.secret = secret;
		}

		public String getIssuer() {
			return issuer;
		}

		public void setIssuer(String issuer) {
			this.issuer = issuer;
		}
	}

	public static class Internal {
		private String secret = "";

		public String getSecret() {
			return secret;
		}

		public void setSecret(String secret) {
			this.secret = secret;
		}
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
