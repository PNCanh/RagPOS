package com.ragpos.common.security;

import com.ragpos.common.web.DomainException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Arrays;

/** Enforces {@link RequirePermission} on controller methods or classes. */
public class PermissionInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        RequirePermission required = method.getMethodAnnotation(RequirePermission.class);
        if (required == null) {
            required = method.getBeanType().getAnnotation(RequirePermission.class);
        }
        if (required == null) {
            return true;
        }
        AuthenticatedPrincipal principal = CurrentPrincipal.from(request);
        boolean allowed = Arrays.stream(required.value()).anyMatch(principal::hasPermission);
        if (!allowed) {
            throw DomainException.forbidden("PERMISSION_DENIED", "Bạn không có quyền thực hiện thao tác này.");
        }
        return true;
    }
}
