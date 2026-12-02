package com.gymvip.controller;

import com.gymvip.dto.DniLookupRequest;
import com.gymvip.dto.IdentityLookupResponse;
import com.gymvip.service.IdentityLookupService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/**
 * Controlador REST para consultas autoritativas de identidad.
 * Acceso restringido exclusivamente a roles operativos: ADMIN y RECEPCION.
 * Soporta solicitudes POST (body JSON) y GET (query param ?dni=...).
 */
@RestController
@RequestMapping("/api/v1/identity")
@Validated
public class IdentityController {

    private final IdentityLookupService identityLookupService;
    private final com.gymvip.security.TenantScopeResolver scopes;
    private final com.gymvip.service.AuditService audit;

    public IdentityController(IdentityLookupService identityLookupService,com.gymvip.security.TenantScopeResolver scopes,
            com.gymvip.service.AuditService audit) {
        this.identityLookupService = identityLookupService;
        this.scopes = scopes;
        this.audit = audit;
    }

    /**
     * Consulta en tiempo real los datos asociados a un DNI peruano (8 dígitos) vía POST.
     */
    @PostMapping("/dni/lookup")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE', 'RECEPCION')")
    public ResponseEntity<IdentityLookupResponse> lookupDniPost(@Valid @RequestBody DniLookupRequest request,
            org.springframework.security.core.Authentication auth,@RequestParam(required=false) java.util.UUID organizationId,
            @RequestParam(required=false) java.util.UUID branchId) {
        authorize(auth,organizationId,branchId);
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(identityLookupService.lookupDni(request.dni()));
    }

    /**
     * Consulta en tiempo real los datos asociados a un DNI peruano (8 dígitos) vía GET.
     * Permite clientes estándar y consultas directas con query param: /api/v1/identity/dni/lookup?dni=12345678
     */
    @GetMapping("/dni/lookup")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE', 'RECEPCION')")
    public ResponseEntity<IdentityLookupResponse> lookupDniGet(
            @RequestParam(name = "dni", required = true)
            @NotBlank(message = "El número de DNI es obligatorio")
            @Pattern(regexp = "^\\d{8}$", message = "El DNI debe constar exactamente de 8 dígitos numéricos")
            String dni,org.springframework.security.core.Authentication auth,@RequestParam(required=false) java.util.UUID organizationId,
            @RequestParam(required=false) java.util.UUID branchId
    ) {
        authorize(auth,organizationId,branchId);
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(identityLookupService.lookupDni(dni));
    }
    private void authorize(org.springframework.security.core.Authentication auth,java.util.UUID organization,java.util.UUID branch){
        var scope=scopes.operationalScopeForActor(scopes.resolveActor(auth),organization,branch);
        audit.recordEvent(auth.getName(),"DNI_LOOKUP_REQUESTED","IdentityLookup",scope.organizationId().toString(),
                scope.branchId()==null?"Consulta de identidad en la empresa seleccionada.":"Consulta de identidad en la sede seleccionada: "+scope.branchId());
    }
}
