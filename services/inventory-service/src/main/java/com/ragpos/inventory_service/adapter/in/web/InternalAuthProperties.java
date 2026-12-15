package com.ragpos.inventory_service.adapter.in.web;

import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "inventory.internal-auth")
public class InternalAuthProperties {

	private Map<String, String> credentials = new HashMap<>();

	public Map<String, String> getCredentials() {
		return credentials;
	}

	public void setCredentials(Map<String, String> credentials) {
		this.credentials = credentials == null ? new HashMap<>() : new HashMap<>(credentials);
	}
}
