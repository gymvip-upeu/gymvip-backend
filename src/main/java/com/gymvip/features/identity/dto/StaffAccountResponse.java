package com.gymvip.features.identity.dto;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;

public record StaffAccountResponse(
        UUID id,
        String email,
        Set<String> roles,
        String status,
        boolean mfaEnabled,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        String firstName,
        String lastName,
        String phone,
        UUID organizationId,
        UUID primaryBranchId
) {
    public StaffAccountResponse(UUID id, String email, Set<String> roles, String status,
                                boolean mfaEnabled, LocalDateTime createdAt, LocalDateTime updatedAt,
                                String firstName, String lastName, String phone) {
        this(id,email,roles,status,mfaEnabled,createdAt,updatedAt,firstName,lastName,phone,null,null);
    }
    public StaffAccountResponse(UUID id, String email, Set<String> roles, String status,
                                boolean mfaEnabled, LocalDateTime createdAt, LocalDateTime updatedAt) {
        this(id, email, roles, status, mfaEnabled, createdAt, updatedAt, null, null, null);
    }
}
