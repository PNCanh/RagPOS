package com.ragpos.inventory_service.adapter.in.web;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Provisional per-service credential verifier pending XN-AUTH-03.
 * Fails closed when unconfigured and rejects duplicate credentials across distinct services.
 */
@Component
@EnableConfigurationProperties(InternalAuthProperties.class)
public class CredentialMapServiceCallerVerifier implements ServiceCallerVerifier {

	public static final String CREDENTIAL_HEADER = "X-Internal-Service-Credential";

	private final Map<String, String> serviceCredentials;
	private final Set<String> ambiguousCredentials;

	public CredentialMapServiceCallerVerifier(InternalAuthProperties properties) {
		Map<String, String> cleaned = new java.util.LinkedHashMap<>();
		Map<String, Long> credCounts = new java.util.HashMap<>();
		for (Map.Entry<String, String> entry : properties.getCredentials().entrySet()) {
			String service = entry.getKey() == null ? "" : entry.getKey().trim();
			String cred = entry.getValue() == null ? "" : entry.getValue().trim();
			if (!service.isEmpty() && !cred.isEmpty()) {
				cleaned.put(service, cred);
				credCounts.merge(cred, 1L, Long::sum);
			}
		}
		this.ambiguousCredentials = credCounts.entrySet().stream()
				.filter(e -> e.getValue() > 1)
				.map(Map.Entry::getKey)
				.collect(Collectors.toUnmodifiableSet());
		this.serviceCredentials = Map.copyOf(cleaned);
	}

	@Override
	public Optional<ServiceCallerIdentity> verify(HttpServletRequest request) {
		if (serviceCredentials.isEmpty()) {
			return Optional.empty();
		}
		String presented = request.getHeader(CREDENTIAL_HEADER);
		if (presented == null || presented.isBlank()) {
			return Optional.empty();
		}
		byte[] presentedBytes = presented.trim().getBytes(StandardCharsets.UTF_8);
		for (Map.Entry<String, String> entry : serviceCredentials.entrySet()) {
			byte[] expectedBytes = entry.getValue().getBytes(StandardCharsets.UTF_8);
			if (MessageDigest.isEqual(presentedBytes, expectedBytes)) {
				if (ambiguousCredentials.contains(entry.getValue())) {
					return Optional.empty();
				}
				return Optional.of(new ServiceCallerIdentity(entry.getKey()));
			}
		}
		return Optional.empty();
	}
}
