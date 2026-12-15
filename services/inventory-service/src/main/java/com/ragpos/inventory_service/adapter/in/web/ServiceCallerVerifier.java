package com.ragpos.inventory_service.adapter.in.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;

public interface ServiceCallerVerifier {

	Optional<ServiceCallerIdentity> verify(HttpServletRequest request);
}
