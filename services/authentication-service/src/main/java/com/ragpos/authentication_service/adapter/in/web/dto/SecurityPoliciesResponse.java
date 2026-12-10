package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase.SecurityPoliciesView;
import com.ragpos.authentication_service.application.port.in.SystemAdminUseCase.SecurityPolicyEntryView;
import com.ragpos.authentication_service.domain.model.SecurityPolicySet;

import java.util.List;

public record SecurityPoliciesResponse(
        SecurityPolicySet effective,
        List<SecurityPolicyEntryView> entries
) {
    public static SecurityPoliciesResponse from(SecurityPoliciesView view) {
        return new SecurityPoliciesResponse(view.effective(), view.entries());
    }
}
