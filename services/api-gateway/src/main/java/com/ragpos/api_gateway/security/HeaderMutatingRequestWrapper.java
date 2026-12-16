package com.ragpos.api_gateway.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Strips client-spoofed identity/internal headers and injects authoritative gateway headers
 * across {@code getHeader}, {@code getHeaders}, and {@code getHeaderNames}.
 */
public class HeaderMutatingRequestWrapper extends HttpServletRequestWrapper {

	private final Set<String> strippedLowerNames = new LinkedHashSet<>();
	private final Map<String, String> overriddenValues = new LinkedHashMap<>();
	private final Map<String, String> canonicalNames = new LinkedHashMap<>();

	public HeaderMutatingRequestWrapper(HttpServletRequest request, Collection<String> headersToStrip) {
		super(request);
		for (String header : headersToStrip) {
			if (header != null && !header.isBlank()) {
				strippedLowerNames.add(header.toLowerCase(Locale.ROOT));
			}
		}
	}

	public void setHeader(String name, String value) {
		String lower = name.toLowerCase(Locale.ROOT);
		overriddenValues.put(lower, value);
		canonicalNames.put(lower, name);
	}

	@Override
	public String getHeader(String name) {
		if (name == null) {
			return null;
		}
		String lower = name.toLowerCase(Locale.ROOT);
		if (overriddenValues.containsKey(lower)) {
			return overriddenValues.get(lower);
		}
		if (strippedLowerNames.contains(lower)) {
			return null;
		}
		return super.getHeader(name);
	}

	@Override
	public Enumeration<String> getHeaders(String name) {
		if (name == null) {
			return Collections.emptyEnumeration();
		}
		String lower = name.toLowerCase(Locale.ROOT);
		if (overriddenValues.containsKey(lower)) {
			return Collections.enumeration(List.of(overriddenValues.get(lower)));
		}
		if (strippedLowerNames.contains(lower)) {
			return Collections.emptyEnumeration();
		}
		return super.getHeaders(name);
	}

	@Override
	public Enumeration<String> getHeaderNames() {
		List<String> names = new ArrayList<>();
		Set<String> seenLower = new LinkedHashSet<>();

		Enumeration<String> parentNames = super.getHeaderNames();
		while (parentNames != null && parentNames.hasMoreElements()) {
			String parentName = parentNames.nextElement();
			String lower = parentName.toLowerCase(Locale.ROOT);
			if (strippedLowerNames.contains(lower) || overriddenValues.containsKey(lower)) {
				continue;
			}
			if (seenLower.add(lower)) {
				names.add(parentName);
			}
		}

		for (Map.Entry<String, String> entry : canonicalNames.entrySet()) {
			if (seenLower.add(entry.getKey())) {
				names.add(entry.getValue());
			}
		}

		return Collections.enumeration(names);
	}
}
