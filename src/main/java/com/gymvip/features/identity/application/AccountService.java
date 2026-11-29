package com.gymvip.features.identity.application;

import com.gymvip.features.identity.dto.CreateStaffAccountRequest;
import com.gymvip.features.identity.dto.UpdateStaffRoleRequest;
import com.gymvip.features.identity.dto.UpdateStaffStatusRequest;
import com.gymvip.features.identity.dto.UpdateStaffProfileRequest;
import com.gymvip.features.identity.dto.StaffAccountResponse;
import com.gymvip.entity.AuditEvent;

import java.util.List;
import java.util.UUID;

public interface AccountService {
    List<StaffAccountResponse> listStaffAccounts(String actorEmail);
    List<StaffAccountResponse> listStaffAccounts(String actorEmail, UUID organizationId, UUID branchId);
    List<AuditEvent> listRecentStaffAuditEvents(String actorEmail, UUID organizationId, UUID branchId);
    StaffAccountResponse getById(UUID id, String actorEmail);
    StaffAccountResponse createStaffAccount(CreateStaffAccountRequest request, String actorEmail);
    StaffAccountResponse updateRole(UUID id, UpdateStaffRoleRequest request, String actorEmail);
    StaffAccountResponse updatePrivilegedRole(UUID id, UpdateStaffRoleRequest request, String actorEmail);
    StaffAccountResponse updateStatus(UUID id, UpdateStaffStatusRequest request, String actorEmail);
    StaffAccountResponse updateProfile(UUID id, UpdateStaffProfileRequest request, String actorEmail);
    void revokeSessions(UUID id, String actorEmail);

    default List<AuditEvent> listAccountAuditHistory(UUID accountId, String actorEmail) {
        return List.of();
    }

    default List<AuditEvent> listRecentStaffAuditEvents(String actorEmail) {
        return List.of();
    }
}
