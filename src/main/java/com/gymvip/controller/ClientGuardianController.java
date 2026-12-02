package com.gymvip.controller;

import com.gymvip.dto.ClientGuardianDtos.*;
import com.gymvip.service.ClientGuardianService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/clients/{clientId}/guardians")
@org.springframework.transaction.annotation.Transactional
public class ClientGuardianController {

    private final ClientGuardianService guardianService;
    private final com.gymvip.security.MemberOperationScopeGuard scope;

    public ClientGuardianController(ClientGuardianService guardianService,com.gymvip.security.MemberOperationScopeGuard scope) {
        this.guardianService = guardianService;
        this.scope = scope;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE', 'RECEPCION')")
    public List<GuardianDto> listGuardians(@PathVariable UUID clientId,Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scope.requireClient(clientId,scope.scope(auth,organizationId,branchId),false);
        return guardianService.listGuardians(clientId);
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE', 'RECEPCION')")
    @ResponseStatus(HttpStatus.CREATED)
    public GuardianDto addGuardian(
            @PathVariable UUID clientId,
            @Valid @RequestBody GuardianCreateRequest request,
            Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId
    ) {
        scope.requireClient(clientId,scope.scope(auth,organizationId,branchId),true);
        return guardianService.addGuardian(clientId, request, auth.getName());
    }

    @DeleteMapping("/{guardianId}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeGuardian(
            @PathVariable UUID clientId,
            @PathVariable UUID guardianId,
            Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId
    ) {
        scope.requireClient(clientId,scope.scope(auth,organizationId,branchId),true);
        guardianService.removeGuardian(clientId, guardianId, auth.getName());
    }
}
