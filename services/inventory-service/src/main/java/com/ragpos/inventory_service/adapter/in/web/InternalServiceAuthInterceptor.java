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
	public static final String CALLER_PAYMENT = "payment-service";

	private static final Pattern INTERNAL_OP_PATH = Pattern.compile(
			"^/internal/inventory/operations/([A-Za-z0-9_]+)/[^/]+$");
	private static final Pattern RESERVATION_RELEASE_PATH = Pattern.compile(
			"^/internal/inventory/reservations/[0-9a-fA-F-]{36}/release$");
	private static final Pattern RESERVATION_ISSUE_PATH = Pattern.compile(
			"^/internal/inventory/reservations/[0-9a-fA-F-]{36}/issue$");
	private static final Pattern RESERVATION_LATE_PAY_PATH = Pattern.compile(
			"^/internal/inventory/reservations/[0-9a-fA-F-]{36}/late-payment-alert$");
	private static final Pattern RESERVATION_BY_ORDER_PATH = Pattern.compile(
			"^/internal/inventory/reservations/by-order/[0-9a-fA-F-]{36}$");

	private final ServiceCallerVerifier verifier;

	public InternalServiceAuthInterceptor(ServiceCallerVerifier verifier) {
		this.verifier = verifier;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
		if (request.getHeader("X-Internal-Token") != null
				&& request.getHeader(CredentialMapServiceCallerVerifier.CREDENTIAL_HEADER) != null) {
			throw InventoryException.unauthorized("AMBIGUOUS_INTERNAL_CREDENTIAL", "Chỉ dùng một cơ chế xác thực nội bộ.");
		}
		if (handler instanceof org.springframework.web.method.HandlerMethod method
				&& method.getBeanType() == InternalReservationController.class) {
			Object value = request.getAttribute(com.ragpos.common.security.AuthenticatedPrincipal.REQUEST_ATTRIBUTE);
			if (!(value instanceof com.ragpos.common.security.AuthenticatedPrincipal principal) || !principal.internal()) {
				throw InventoryException.unauthorized("INVALID_INTERNAL_TOKEN", "Thiếu danh tính nội bộ.");
			}
			principal.requireTenantId();
			boolean payment = CALLER_PAYMENT.equals(principal.sourceService());
			if (!CALLER_ORDER.equals(principal.sourceService())
					&& !(payment && java.util.Set.of("get", "guarantee").contains(method.getMethod().getName()))) {
				throw InventoryException.forbidden("INTERNAL_SERVICE_FORBIDDEN", "Dịch vụ không được phép.");
			}
			return true;
		}
		ServiceCallerIdentity identity = verifier.verify(request)
				.orElseThrow(() -> InventoryException.unauthorized(
						"INVALID_INTERNAL_CREDENTIAL", "Thiếu hoặc sai thông tin xác thực dịch vụ nội bộ."));

		String source = request.getHeader("X-Source-Service");
		if (source != null && !identity.serviceId().equals(source)) {
			throw InventoryException.forbidden("INTERNAL_SERVICE_FORBIDDEN", "Danh tính dịch vụ không khớp.");
		}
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
		if (CALLER_PAYMENT.equals(serviceId)) {
			return "POST".equalsIgnoreCase(method) && RESERVATION_LATE_PAY_PATH.matcher(path).matches();
		}
		if (CALLER_ORDER.equals(serviceId)) {
			if ("POST".equalsIgnoreCase(method) && "/internal/inventory/products/count-status".equals(path)) {
				return true;
			}
			if ("POST".equalsIgnoreCase(method) && "/internal/inventory/reservations".equals(path)) {
				return true;
			}
			if ("POST".equalsIgnoreCase(method) && (RESERVATION_RELEASE_PATH.matcher(path).matches()
					|| RESERVATION_ISSUE_PATH.matcher(path).matches()
					|| RESERVATION_LATE_PAY_PATH.matcher(path).matches())) {
				return true;
			}
			if ("GET".equalsIgnoreCase(method) && RESERVATION_BY_ORDER_PATH.matcher(path).matches()) {
				return true;
			}
			if ("GET".equalsIgnoreCase(method)) {
				Matcher matcher = INTERNAL_OP_PATH.matcher(path);
				if (matcher.matches()) {
					String opType = matcher.group(1);
					return "RESERVE_ORDER".equals(opType)
							|| "RELEASE_RESERVATION".equals(opType)
							|| "ISSUE_ORDER".equals(opType);
				}
			}
			return false;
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
