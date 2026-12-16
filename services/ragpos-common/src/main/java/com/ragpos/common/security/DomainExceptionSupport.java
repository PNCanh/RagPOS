package com.ragpos.common.security;

import com.ragpos.common.web.DomainException;

/** Small indirection so the security package can raise web errors without a package cycle in readers' heads. */
final class DomainExceptionSupport {
    private DomainExceptionSupport() {
    }

    static DomainException forbidden(String code, String message) {
        return DomainException.forbidden(code, message);
    }
}
