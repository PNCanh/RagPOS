package com.ragpos.product_service.adapter.in.web;

import com.ragpos.product_service.domain.model.ProductException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Enforces verified service-to-service identity and endpoint authorization matrix on /internal/**.
 */
@Component
public class InternalServiceAuthInterceptor implements HandlerInterceptor {

	private static final Set<String> ALLOWED_PRODUCT_READ_CALLERS = Set.of("inventory-service", "order-service");

	private final ServiceCallerVerifier verifier;

	public InternalServiceAuthInterceptor(ServiceCallerVerifier verifier) {
		this.verifier = verifier;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
		ServiceCallerIdentity identity = verifier.verify(request)
				.orElseThrow(() -> ProductException.unauthorized(
						"INVALID_INTERNAL_CREDENTIAL", "Thiếu hoặc sai thông tin xác thực dịch vụ nội bộ."));

		if (!isAllowed(identity.serviceId(), request.getMethod(), request.getRequestURI())) {
			throw ProductException.forbidden(
					"INTERNAL_SERVICE_FORBIDDEN", "Dịch vụ không được phép truy cập endpoint nội bộ này.");
		}

		request.setAttribute(ServiceCallerIdentity.REQUEST_ATTRIBUTE, identity);
		return true;
	}

	private static boolean isAllowed(String serviceId, String method, String path) {
		if (!ALLOWED_PRODUCT_READ_CALLERS.contains(serviceId)) {
			return false;
		}
		if (path == null || !path.startsWith("/internal/products/")) {
			return false;
		}
		if ("GET".equalsIgnoreCase(method)) {
			return true;
		}
		return "POST".equalsIgnoreCase(method) && "/internal/products/batch-lookup".equals(path);
	}
}
