package com.gymvip.features.members.api;

import com.gymvip.features.members.dto.UpdateClientRequest;
import com.gymvip.features.members.dto.ClientChangeResponse;
import com.gymvip.features.members.dto.ClientDetailResponse;
import com.gymvip.shared.dto.PageResponse;
import com.gymvip.features.members.application.ClientEditingService;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/clients")
public class ClientEditingController {
    private final ClientEditingService service;
    private final com.gymvip.security.TenantScopeResolver scopes;
    public ClientEditingController(ClientEditingService service, com.gymvip.security.TenantScopeResolver scopes) {
        this.service=service; this.scopes=scopes;
    }
    @PutMapping("/{id}")
    @PreAuthorize("(hasAuthority('members.update') or hasAnyRole('ADMIN','GERENTE','RECEPCION','SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE')) and !hasRole('CLIENTE')")
    public ClientDetailResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateClientRequest request, Authentication actor,
            @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId) {
        return service.update(id,request,actor.getName(),scopes.operationalScope(actor,organizationId,branchId));
    }
    @GetMapping("/{id}/changes")
    @PreAuthorize("hasAnyRole('ADMIN','GERENTE','AUDITOR','SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','AUDITOR_EMPRESA') and !hasRole('CLIENTE')")
    public PageResponse<ClientChangeResponse> history(@PathVariable UUID id,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size, Authentication actor,
            @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId) {
        return PageResponse.from(service.history(id,page,size,scopes.operationalScope(actor,organizationId,branchId)));
    }
}
