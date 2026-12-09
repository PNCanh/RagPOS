package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.domain.model.PermissionEffect;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;

public record UpdateStaffPermissionsRequest(
        @NotNull(message = "Danh sách quyền ngoại lệ không được để trống.")
        List<@NotNull(message = "Phần tử quyền ngoại lệ không được để trống.") @Valid OverrideEntry> overrides
) {
    public record OverrideEntry(
            @NotBlank(message = "Mã quyền không được để trống.")
            String permissionCode,
            @NotNull(message = "Hiệu lực quyền (ALLOW/DENY) không được để trống.")
            PermissionEffect effect
    ) {
    }
}
