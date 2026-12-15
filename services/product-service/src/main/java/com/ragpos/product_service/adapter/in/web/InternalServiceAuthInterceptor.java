package com.ragpos.product_service.adapter.in.web;

import com.ragpos.product_service.domain.model.ProductException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Enforces verified service-to-service identity and strict endpoint allowlist on /internal/** (D2-08C).
 */
@Component
public class InternalServiceAuthInterceptor implements HandlerInterceptor {

	public static final String CALLER_INVENTORY = "inventory-service";
	public static final String CALLER_ORDER = "order-service";

	private static final Set<String> ALLOWED_PRODUCT_READ_CALLERS = Set.of(CALLER_INVENTORY, CALLER_ORDER);
	private static final Pattern PRODUCT_BY_ID_PATH = Pattern.compile("^/internal/products/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

	private final ServiceCallerVerifier verifier;

	public InternalServiceAuthInterceptor(ServiceCallerVerifier verifier) {
		this.verifier = verifier;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
		ServiceCallerIdentity identity = verifier.verify(request)
				.orElseThrow(() -> ProductException.unauthorized(
						"INVALID_INTERNAL_CREDENTIAL", "Thiếu hoặc sai thông tin xác thực dịch vụ nội bộ."));

		if (!isAllowed(identity.serviceId(), request.getMethod(), request.getRequestURI(), request.getParameter("activeOnly"))) {
			throw ProductException.forbidden(
					"INTERNAL_SERVICE_FORBIDDEN", "Dịch vụ không được phép truy cập endpoint nội bộ này.");
		}

		request.setAttribute(ServiceCallerIdentity.REQUEST_ATTRIBUTE, identity);
		return true;
	}

	private static boolean isAllowed(String serviceId, String method, String path, String activeOnlyParam) {
		if (!ALLOWED_PRODUCT_READ_CALLERS.contains(serviceId) || path == null) {
			return false;
		}
		if ("POST".equalsIgnoreCase(method) && "/internal/products/batch-lookup".equals(path)) {
			return true;
		}
		if ("GET".equalsIgnoreCase(method) && PRODUCT_BY_ID_PATH.matcher(path).matches()) {
			return true;
		}
		if ("GET".equalsIgnoreCase(method)
				&& ("/internal/products/lookup".equals(path) || "/internal/products/catalog".equals(path))) {
			if (CALLER_ORDER.equals(serviceId)) {
				// Roadmap matrix: order-service lookup is restricted to activeOnly=true (cannot lookup discontinued for new sale).
				return "true".equalsIgnoreCase(activeOnlyParam);
			}
			return true;
		}
		return false;
	}
}
