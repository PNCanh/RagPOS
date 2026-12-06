package com.ragpos.authentication_service.adapter.in.web.dto;

import com.ragpos.authentication_service.domain.model.PermissionEffect;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/** Full replacement of a staff member's user_permissions rows; an empty list clears every override. */
public record ReplacePermissionsRequest(
        @NotNull(message = "Danh sách quyền không được để trống (gửi [] để xóa toàn bộ quyền bổ sung).")
        List<@Valid Override> overrides
) {
    public record Override(
            @NotBlank(message = "Thiếu mã quyền.")
            String permissionCode,

            @NotNull(message = "Hiệu lực phải là ALLOW hoặc DENY.")
            PermissionEffect effect
    ) {
    }
}
