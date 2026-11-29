package com.gymvip.features.memberships.api;

import com.gymvip.features.memberships.dto.MembershipQuoteRequest;
import com.gymvip.features.memberships.dto.MembershipSaleRequest;
import com.gymvip.features.memberships.dto.MembershipQuoteResponse;
import com.gymvip.features.memberships.dto.MembershipSaleResponse;
import com.gymvip.features.memberships.application.MembershipService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/memberships")
@PreAuthorize("hasAuthority('memberships.read')")
public class MembershipController {
    private final MembershipService service;
    private final com.gymvip.security.TenantScopeResolver scope;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    public MembershipController(MembershipService service, com.gymvip.security.TenantScopeResolver scope, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.service = service; this.scope=scope; this.jdbc=jdbc;
    }
    private void requireClient(UUID client, Authentication auth) {
        var target=jdbc.queryForList("""
            SELECT COALESCE(a.organization_id,b.organization_id,CAST(? AS uuid)) AS organization_id,
                COALESCE(c.branch_id,a.primary_branch_id) AS branch_id
            FROM clients c LEFT JOIN accounts a ON a.id=c.account_id
            LEFT JOIN branches b ON b.id=c.branch_id WHERE c.id=?
            """,com.gymvip.security.TenantScopeResolver.DEFAULT_ORG_ID,client).stream().findFirst()
                .orElseThrow(()->new com.gymvip.exception.ResourceNotFoundException("Cliente no encontrado."));
        var actor=scope.resolveActor(auth);
        scope.effectiveOrganizationId(actor,(UUID)target.get("organization_id"));
        if (!scope.isCompanyWideRole(actor)) {
            UUID branch=(UUID)target.get("branch_id");
            if (branch==null && com.gymvip.security.TenantScopeResolver.DEFAULT_ORG_ID.equals(target.get("organization_id"))) {
                branch=com.gymvip.security.TenantScopeResolver.DEFAULT_BRANCH_ID;
            }
            if (branch==null) throw com.gymvip.security.StaffAccessPolicy.denied();
            scope.effectiveBranchId(actor,branch);
        }
    }
    @PreAuthorize("hasAuthority('payments.read') or hasAnyRole('ADMIN','GERENTE','RECEPCION','SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','CAJERO')")
    @GetMapping("/payment-methods") public List<String> methods() { return service.paymentMethods(); }
    @PostMapping("/quote") public MembershipQuoteResponse quote(@Valid @RequestBody MembershipQuoteRequest request, Authentication auth) {
        requireClient(request.clientId(),auth);
        return service.quote(request);
    }
    @PreAuthorize("hasAuthority('payments.create')")
    @PostMapping("/sales") public MembershipSaleResponse sell(@Valid @RequestBody MembershipSaleRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, Authentication auth) {
        requireClient(request.clientId(),auth);
        return service.sell(request, key, auth.getName());
    }
    @GetMapping("/clients/{clientId}/history") public List<MembershipSaleResponse> history(@PathVariable UUID clientId, Authentication auth) {
        requireClient(clientId,auth);
        return service.history(clientId);
    }
}
