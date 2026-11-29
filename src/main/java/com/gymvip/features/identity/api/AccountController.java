package com.gymvip.features.identity.api;

import com.gymvip.features.identity.dto.CreateStaffAccountRequest;
import com.gymvip.features.identity.dto.UpdateStaffRoleRequest;
import com.gymvip.features.identity.dto.UpdateStaffStatusRequest;
import com.gymvip.features.identity.dto.UpdateStaffProfileRequest;
import com.gymvip.features.identity.dto.StaffAccountResponse;
import com.gymvip.features.identity.application.AccountService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/accounts")
@PreAuthorize("hasAuthority('employees.read')")
public class AccountController {

    private final AccountService accountService;

    public AccountController(AccountService accountService) {
        this.accountService = accountService;
    }

    @GetMapping
    public ResponseEntity<List<StaffAccountResponse>> listAccounts(Authentication authentication,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        return ResponseEntity.ok(accountService.listStaffAccounts(authentication.getName(),organizationId,branchId));
    }

    @GetMapping("/{id}")
    public ResponseEntity<StaffAccountResponse> getAccount(@PathVariable UUID id, Authentication authentication) {
        return ResponseEntity.ok(accountService.getById(id, authentication.getName()));
    }

    @PostMapping
    public ResponseEntity<StaffAccountResponse> createStaffAccount(
            @Valid @RequestBody CreateStaffAccountRequest request,
            Authentication authentication
    ) {
        String actor = authentication == null ? null : authentication.getName();
        StaffAccountResponse created = accountService.createStaffAccount(request, actor);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PatchMapping("/{id}/role")
    public ResponseEntity<StaffAccountResponse> updateRole(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateStaffRoleRequest request,
            Authentication authentication
    ) {
        String actor = authentication == null ? null : authentication.getName();
        StaffAccountResponse updated = accountService.updateRole(id, request, actor);
        return ResponseEntity.ok(updated);
    }

    @PatchMapping("/{id}/status")
    public ResponseEntity<StaffAccountResponse> updateStatus(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateStaffStatusRequest request,
            Authentication authentication
    ) {
        String actor = authentication == null ? null : authentication.getName();
        StaffAccountResponse updated = accountService.updateStatus(id, request, actor);
        return ResponseEntity.ok(updated);
    }

    @PatchMapping("/{id}")
    public ResponseEntity<StaffAccountResponse> updateProfile(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateStaffProfileRequest request,
            Authentication authentication
    ) {
        String actor = authentication == null ? null : authentication.getName();
        return ResponseEntity.ok(accountService.updateProfile(id, request, actor));
    }

    @PostMapping("/{id}/revoke-sessions")
    public ResponseEntity<Void> revokeSessions(
            @PathVariable UUID id,
            Authentication authentication
    ) {
        String actor = authentication == null ? null : authentication.getName();
        accountService.revokeSessions(id, actor);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/audit")
    public ResponseEntity<List<com.gymvip.entity.AuditEvent>> accountAudit(@PathVariable UUID id, Authentication authentication) {
        return ResponseEntity.ok(accountService.listAccountAuditHistory(id, authentication.getName()));
    }

    @GetMapping("/audit")
    public ResponseEntity<List<com.gymvip.entity.AuditEvent>> recentStaffAudit(Authentication authentication,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        return ResponseEntity.ok(accountService.listRecentStaffAuditEvents(authentication.getName(),organizationId,branchId));
    }
}
