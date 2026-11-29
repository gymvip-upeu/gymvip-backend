package com.gymvip.features.identity.dto;

import jakarta.validation.constraints.NotBlank;

public record UpdateStaffRoleRequest(
        @NotBlank(message = "El rol es obligatorio (ADMIN, RECEPCION)")
        String role
) {}
