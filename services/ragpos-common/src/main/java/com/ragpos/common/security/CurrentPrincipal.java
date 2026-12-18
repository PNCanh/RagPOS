package com.ragpos.common.security;

import com.ragpos.common.web.DomainException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/**
 * Resolves {@link AuthenticatedPrincipal} controller parameters and offers a static accessor for filters/interceptors.
 */
public class CurrentPrincipal implements HandlerMethodArgumentResolver {

    public static AuthenticatedPrincipal from(HttpServletRequest request) {
        Object attribute = request.getAttribute(AuthenticatedPrincipal.REQUEST_ATTRIBUTE);
        if (attribute instanceof AuthenticatedPrincipal principal) {
            return principal;
        }
        throw DomainException.unauthorized("UNAUTHENTICATED", "Yêu cầu chưa được xác thực.");
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return AuthenticatedPrincipal.class.equals(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                                  NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
        HttpServletRequest request = webRequest.getNativeRequest(HttpServletRequest.class);
        if (request == null) {
            throw DomainException.unauthorized("UNAUTHENTICATED", "Yêu cầu chưa được xác thực.");
        }
        return from(request);
    }
}
