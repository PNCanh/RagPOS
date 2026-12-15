package com.ragpos.product_service.adapter.in.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;

/**
 * Port for verifying internal service-to-service caller identity.
 * Isolated so the verification mechanism can be swapped cleanly once XN-AUTH-03 is finalized.
 */
public interface ServiceCallerVerifier {

	Optional<ServiceCallerIdentity> verify(HttpServletRequest request);
}
