package com.gymvip.features.members.api;

import com.gymvip.features.members.dto.RegisterClientRequest;
import com.gymvip.features.members.dto.ClientDetailResponse;
import com.gymvip.features.members.dto.ClientResponse;
import com.gymvip.shared.dto.PageResponse;
import com.gymvip.features.members.application.ClientService;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/clients")
@PreAuthorize("hasAnyRole('ADMIN', 'GERENTE', 'RECEPCION', 'SUPER_ADMIN', 'ADMIN_EMPRESA', 'GERENTE_GENERAL', 'GERENTE_SEDE', 'AUDITOR', 'AUDITOR_EMPRESA')")
public class ClientController {

    private final ClientService clientService;

    private final com.gymvip.security.TenantScopeResolver scopes;
    public ClientController(ClientService clientService, com.gymvip.security.TenantScopeResolver scopes) {
        this.clientService = clientService;
        this.scopes = scopes;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('members.create') or hasAnyRole('ADMIN', 'GERENTE', 'RECEPCION', 'SUPER_ADMIN', 'ADMIN_EMPRESA', 'GERENTE_GENERAL', 'GERENTE_SEDE')")
    public ResponseEntity<ClientResponse> registerClient(
            @Valid @RequestBody RegisterClientRequest request,
            Authentication authentication, @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId
    ) {
        String actor = authentication != null ? authentication.getName() : "recepcion_sistema";
        var scope = scopes.operationalScope(authentication, organizationId, branchId);
        var operator = scopes.resolveActor(authentication);
        UUID assigned = scope.branchId();
        if (assigned == null) {
            if (scopes.isGlobalPlatformRole(operator)) throw new IllegalArgumentException("Selecciona la sede de alta.");
            assigned = scopes.effectiveBranchId(operator, null);
        }
        ClientResponse response = clientService.registerClient(request, actor, assigned);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping
    @PreAuthorize("(hasAuthority('members.read') or hasAnyRole('ADMIN', 'GERENTE', 'RECEPCION', 'SUPER_ADMIN', 'ADMIN_EMPRESA', 'GERENTE_GENERAL', 'GERENTE_SEDE', 'AUDITOR', 'AUDITOR_EMPRESA')) and !hasRole('CLIENTE')")
    public ResponseEntity<PageResponse<ClientResponse>> searchClients(
            @RequestParam(required = false) String query,
            @PageableDefault(size = 20) Pageable pageable, Authentication authentication,
            @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId
    ) {
        return ResponseEntity.ok(PageResponse.from(clientService.searchClients(query, pageable, scopes.operationalScope(authentication, organizationId, branchId))));
    }

    @GetMapping("/{id}")
    @PreAuthorize("(hasAuthority('members.read') or hasAnyRole('ADMIN', 'GERENTE', 'RECEPCION', 'SUPER_ADMIN', 'ADMIN_EMPRESA', 'GERENTE_GENERAL', 'GERENTE_SEDE', 'AUDITOR', 'AUDITOR_EMPRESA')) and !hasRole('CLIENTE')")
    public ResponseEntity<ClientDetailResponse> getClientById(@PathVariable UUID id, Authentication authentication,
            @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId) {
        return ResponseEntity.ok(clientService.getClientById(id, scopes.operationalScope(authentication, organizationId, branchId)));
    }

    @GetMapping("/code/{memberCode}")
    @PreAuthorize("(hasAuthority('members.read') or hasAnyRole('ADMIN', 'GERENTE', 'RECEPCION', 'SUPER_ADMIN', 'ADMIN_EMPRESA', 'GERENTE_GENERAL', 'GERENTE_SEDE', 'AUDITOR', 'AUDITOR_EMPRESA')) and !hasRole('CLIENTE')")
    public ResponseEntity<ClientDetailResponse> getClientByMemberCode(@PathVariable String memberCode, Authentication authentication,
            @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId) {
        return ResponseEntity.ok(clientService.getClientByMemberCode(memberCode, scopes.operationalScope(authentication, organizationId, branchId)));
    }
}
