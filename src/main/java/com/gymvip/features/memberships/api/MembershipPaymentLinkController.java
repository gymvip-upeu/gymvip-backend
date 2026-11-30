package com.gymvip.features.memberships.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.gymvip.features.memberships.application.MembershipPaymentLinkService;
import com.gymvip.features.orders.application.SupplementPaymentLinkService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;
import java.util.Map;

@RestController
public class MembershipPaymentLinkController {
    private final MembershipPaymentLinkService service;
    private final SupplementPaymentLinkService supplementLinks;
    private final com.gymvip.features.members.application.ClientService clients;
    private final com.gymvip.security.TenantScopeResolver scopes;
    public MembershipPaymentLinkController(MembershipPaymentLinkService service, SupplementPaymentLinkService supplementLinks,
            com.gymvip.features.members.application.ClientService clients, com.gymvip.security.TenantScopeResolver scopes) {
        this.service = service;
        this.supplementLinks = supplementLinks;
        this.clients = clients;
        this.scopes = scopes;
    }

    @GetMapping("/api/v1/memberships/payment-links/config")
    @PreAuthorize("hasAuthority('payments.read') or hasAnyRole('ADMIN','GERENTE','RECEPCION','SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','CAJERO')")
    public Map<String, Object> config() { return Map.of("culqiEnabled", service.available(), "culqiMode", service.mode()); }

    @PostMapping("/api/v1/memberships/payment-links")
    @PreAuthorize("(hasAuthority('payments.create') or hasAnyRole('ADMIN','GERENTE','RECEPCION','SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','CAJERO')) and !hasRole('CLIENTE')")
    public MembershipPaymentLinkService.LinkStatus create(@RequestBody MembershipPaymentLinkService.CreateRequest request,
            Authentication auth, @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId) {
        if (request == null || request.clientId() == null) throw new IllegalArgumentException("El cliente es obligatorio.");
        clients.getClientById(request.clientId(), scopes.operationalScope(auth,organizationId,branchId));
        return service.create(request, auth.getName());
    }

    @GetMapping("/api/v1/memberships/payment-links/{id}")
    @PreAuthorize("(hasAuthority('payments.read') or hasAnyRole('ADMIN','GERENTE','RECEPCION','SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','AUDITOR','AUDITOR_EMPRESA','CONTADOR','CAJERO')) and !hasRole('CLIENTE')")
    public MembershipPaymentLinkService.LinkStatus status(@PathVariable UUID id, Authentication auth,
            @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId) {
        return service.status(id,scopes.operationalScope(auth,organizationId,branchId));
    }

    @PostMapping("/api/v1/payments/culqi/webhook")
    public ResponseEntity<Void> webhook(@RequestBody JsonNode body) throws Exception {
        String eventId = body.path("id").asText(null);
        service.processEvent(eventId);
        supplementLinks.processEvent(eventId);
        return ResponseEntity.ok().build();
    }
}
