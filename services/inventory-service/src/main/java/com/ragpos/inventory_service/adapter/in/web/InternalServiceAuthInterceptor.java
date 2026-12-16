package com.ragpos.inventory_service.adapter.in.web;

import com.ragpos.inventory_service.domain.model.InventoryException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Enforces verified service-to-service identity and strict Phase 1 allowlist on /internal/** (G1, Roadmap §1.7).
 * Only product-service is allowed in Phase 1, restricted strictly to:
 * - POST /internal/inventory/balances/initialize
 * - POST /internal/inventory/initial-stock
 * - GET  /internal/inventory/operations/{INIT_ZERO_BALANCE|INITIAL_STOCK}/{requestKey}
 */
@Component
public class InternalServiceAuthInterceptor implements HandlerInterceptor {

	public static final String CALLER_PRODUCT = "product-service";
	public static final String CALLER_ORDER = "order-service";

	private static final Pattern INTERNAL_OP_PATH = Pattern.compile(
			"^/internal/inventory/operations/([A-Za-z0-9_]+)/[^/]+$");

	private final ServiceCallerVerifier verifier;

	public InternalServiceAuthInterceptor(ServiceCallerVerifier verifier) {
		this.verifier = verifier;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
		ServiceCallerIdentity identity = verifier.verify(request)
				.orElseThrow(() -> InventoryException.unauthorized(
						"INVALID_INTERNAL_CREDENTIAL", "Thiếu hoặc sai thông tin xác thực dịch vụ nội bộ."));

		if (!isAllowed(identity.serviceId(), request.getMethod(), request.getRequestURI())) {
			throw InventoryException.forbidden(
					"INTERNAL_SERVICE_FORBIDDEN", "Dịch vụ không được phép truy cập endpoint nội bộ này.");
		}

		request.setAttribute(ServiceCallerIdentity.REQUEST_ATTRIBUTE, identity);
		return true;
	}

	private static boolean isAllowed(String serviceId, String method, String path) {
		if (serviceId == null || path == null) {
			return false;
		}
		if (CALLER_ORDER.equals(serviceId)) {
			return "POST".equalsIgnoreCase(method) && "/internal/inventory/products/count-status".equals(path);
		}
		if (!CALLER_PRODUCT.equals(serviceId)) {
			return false;
		}
		if ("POST".equalsIgnoreCase(method) && "/internal/inventory/balances/initialize".equals(path)) {
			return true;
		}
		if ("POST".equalsIgnoreCase(method) && "/internal/inventory/initial-stock".equals(path)) {
			return true;
		}
		if ("GET".equalsIgnoreCase(method)) {
			Matcher matcher = INTERNAL_OP_PATH.matcher(path);
			if (matcher.matches()) {
				String opType = matcher.group(1);
				return "INIT_ZERO_BALANCE".equals(opType) || "INITIAL_STOCK".equals(opType);
			}
		}
		return false;
	}
}
