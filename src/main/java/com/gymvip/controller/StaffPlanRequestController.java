package com.gymvip.controller;

import com.gymvip.service.MemberPlanRequestService;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.security.core.Authentication;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Bandeja de lectura para que el futuro panel de gestión revise solicitudes de socios. */
@RestController
@RequestMapping("/api/v1/membership-plan-requests")
@PreAuthorize("hasAnyRole('ADMIN','RECEPCION')")
public class StaffPlanRequestController {
    private final MemberPlanRequestService service;
    private final TenantScopeResolver scope;

    public StaffPlanRequestController(MemberPlanRequestService service, TenantScopeResolver scope) {
        this.service = service;
        this.scope = scope;
    }

    @GetMapping
    public List<MemberPlanRequestService.StaffRequest> list(
            @RequestParam(required = false) String status,
            Authentication authentication
    ) {
        var actor = scope.resolveActor(authentication);
        var organizationId = scope.effectiveOrganizationId(actor, null);
        var branchId = scope.isCompanyWideRole(actor) ? null : scope.effectiveBranchId(actor, null);
        return service.listForStaff(status, organizationId, branchId);
    }
}
