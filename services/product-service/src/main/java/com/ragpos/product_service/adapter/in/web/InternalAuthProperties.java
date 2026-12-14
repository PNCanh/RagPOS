package com.ragpos.product_service.adapter.in.web;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "product.internal-auth")
public class InternalAuthProperties {

	/**
	 * Provisional per-service credential map ({serviceId -> secret}) pending XN-AUTH-03.
	 * Empty by default to guarantee fail-closed behavior.
	 */
	private Map<String, String> credentials = new LinkedHashMap<>();

	public Map<String, String> getCredentials() {
		return credentials;
	}

	public void setCredentials(Map<String, String> credentials) {
		this.credentials = credentials == null ? new LinkedHashMap<>() : new LinkedHashMap<>(credentials);
	}
}
