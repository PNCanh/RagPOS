package com.ragpos.product_service.adapter.in.web;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Provisional credential-bound caller verifier pending XN-AUTH-03 (D2-08C).
 * Rejects duplicate credentials across services at startup, ignores X-Source-Service, and fails closed when unconfigured.
 */
@Component
public class CredentialMapServiceCallerVerifier implements ServiceCallerVerifier {

	public static final String CREDENTIAL_HEADER = "X-Internal-Service-Credential";

	private final Map<String, byte[]> credentialsByService;

	@Autowired
	public CredentialMapServiceCallerVerifier(InternalAuthProperties properties) {
		this(properties == null ? Collections.emptyMap() : properties.getCredentials());
	}

	public CredentialMapServiceCallerVerifier(Map<String, String> rawCredentials) {
		Map<String, byte[]> map = new LinkedHashMap<>();
		Set<String> seenSecrets = new HashSet<>();
		if (rawCredentials != null) {
			for (Map.Entry<String, String> entry : rawCredentials.entrySet()) {
				String serviceId = entry.getKey();
				String secret = entry.getValue();
				if (serviceId != null && !serviceId.isBlank() && secret != null && !secret.isBlank()) {
					if (!seenSecrets.add(secret)) {
						throw new IllegalArgumentException(
								"Duplicate internal service credential configured across services; each caller must have a unique credential.");
					}
					map.put(serviceId.trim(), secret.getBytes(StandardCharsets.UTF_8));
				}
			}
		}
		this.credentialsByService = Collections.unmodifiableMap(map);
	}

	@Override
	public Optional<ServiceCallerIdentity> verify(HttpServletRequest request) {
		if (credentialsByService.isEmpty()) {
			return Optional.empty();
		}
		String provided = request.getHeader(CREDENTIAL_HEADER);
		if (provided == null || provided.isBlank()) {
			return Optional.empty();
		}
		byte[] providedBytes = provided.getBytes(StandardCharsets.UTF_8);
		String matchedServiceId = null;
		for (Map.Entry<String, byte[]> entry : credentialsByService.entrySet()) {
			if (MessageDigest.isEqual(entry.getValue(), providedBytes)) {
				matchedServiceId = entry.getKey();
			}
		}
		return Optional.ofNullable(matchedServiceId).map(ServiceCallerIdentity::new);
	}
}
