package com.gymvip.features.auth.dto;

public record PasswordResetConfirmResponse(
        boolean success,
        String message
) {}
