package com.ragpos.api_gateway.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Request wrapper that removes disallowed internal/identity headers case-insensitively before proxying.
 */
public class HeaderMutatingRequestWrapper extends HttpServletRequestWrapper {

    private final Set<String> strippedHeadersLower;

    public HeaderMutatingRequestWrapper(HttpServletRequest request, Set<String> strippedHeaders) {
        super(request);
        this.strippedHeadersLower = strippedHeaders.stream()
                .map(name -> name.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public String getHeader(String name) {
        if (isStripped(name)) {
            return null;
        }
        return super.getHeader(name);
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
        if (isStripped(name)) {
            return Collections.emptyEnumeration();
        }
        return super.getHeaders(name);
    }

    @Override
    public Enumeration<String> getHeaderNames() {
        Enumeration<String> original = super.getHeaderNames();
        if (original == null) {
            return Collections.emptyEnumeration();
        }
        List<String> filtered = new ArrayList<>();
        while (original.hasMoreElements()) {
            String name = original.nextElement();
            if (!isStripped(name)) {
                filtered.add(name);
            }
        }
        return Collections.enumeration(filtered);
    }

    @Override
    public int getIntHeader(String name) {
        if (isStripped(name)) {
            return -1;
        }
        return super.getIntHeader(name);
    }

    @Override
    public long getDateHeader(String name) {
        if (isStripped(name)) {
            return -1L;
        }
        return super.getDateHeader(name);
    }

    private boolean isStripped(String name) {
        return name != null && strippedHeadersLower.contains(name.toLowerCase(Locale.ROOT));
    }
}
