package com.gymvip.dto;

public record PasswordResetConfirmResponse(
        boolean success,
        String message
) {}
