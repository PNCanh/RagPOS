package com.ragpos.authentication_service.application.port.out;

import com.ragpos.authentication_service.domain.model.SecurityPolicySet;

/**
 * Loads active security policies with fallback to system defaults.
 */
public interface SecurityPolicyProvider {

    SecurityPolicySet loadPolicies();
}
