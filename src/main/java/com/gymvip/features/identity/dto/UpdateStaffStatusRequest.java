package com.gymvip.features.identity.dto;

import jakarta.validation.constraints.NotBlank;

public record UpdateStaffStatusRequest(
        @NotBlank(message = "El estado es obligatorio (ACTIVO, INACTIVO)")
        String status
) {}
