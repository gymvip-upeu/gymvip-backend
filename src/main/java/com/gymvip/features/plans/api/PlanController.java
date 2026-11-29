package com.gymvip.features.plans.api;

import com.gymvip.features.plans.dto.CreatePlanRequest;
import com.gymvip.features.plans.dto.UpdatePlanRequest;
import com.gymvip.features.plans.dto.UpdatePlanStatusRequest;
import com.gymvip.features.plans.dto.PlanResponse;
import com.gymvip.features.plans.application.PlanService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/plans")
public class PlanController {

    private final PlanService planService;
    private final com.gymvip.security.TenantScopeResolver scope;

    public PlanController(PlanService planService, com.gymvip.security.TenantScopeResolver scope) {
        this.planService = planService;
        this.scope = scope;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('plans.read')")
    public ResponseEntity<List<PlanResponse>> listPlans(@RequestParam(required = false) String status,
            @RequestParam(required = false) UUID organizationId, Authentication authentication) {
        return ResponseEntity.ok(planService.listPlans(status, organization(authentication, organizationId)));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('plans.read')")
    public ResponseEntity<PlanResponse> getPlanById(@PathVariable UUID id,
            @RequestParam(required = false) UUID organizationId, Authentication authentication) {
        return ResponseEntity.ok(planService.getPlanById(id, organization(authentication, organizationId)));
    }

    @PostMapping
    @PreAuthorize("hasAuthority('plans.manage')")
    public ResponseEntity<PlanResponse> createPlan(
            @Valid @RequestBody CreatePlanRequest request,
            @RequestParam(required = false) UUID organizationId,
            Authentication authentication
    ) {
        String actor = authentication != null ? authentication.getName() : "admin_sistema";
        PlanResponse response = planService.createPlan(request, actor, organization(authentication, organizationId));
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('plans.manage')")
    public ResponseEntity<PlanResponse> updatePlan(
            @PathVariable UUID id,
            @Valid @RequestBody UpdatePlanRequest request,
            @RequestParam(required = false) UUID organizationId,
            Authentication authentication
    ) {
        String actor = authentication != null ? authentication.getName() : "admin_sistema";
        PlanResponse response = planService.updatePlan(id, request, actor, organization(authentication, organizationId));
        return ResponseEntity.ok(response);
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize("hasAuthority('plans.manage')")
    public ResponseEntity<PlanResponse> updateStatus(
            @PathVariable UUID id,
            @Valid @RequestBody UpdatePlanStatusRequest request,
            @RequestParam(required = false) UUID organizationId,
            Authentication authentication
    ) {
        String actor = authentication != null ? authentication.getName() : "admin_sistema";
        PlanResponse response = planService.setStatus(id, request, actor, organization(authentication, organizationId));
        return ResponseEntity.ok(response);
    }
    private UUID organization(Authentication authentication, UUID requested) {
        return scope.operationalScope(authentication, requested, null).organizationId();
    }
}
