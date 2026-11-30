package com.gymvip.features.memberships.api;

import com.gymvip.features.plans.dto.PlanResponse;
import com.gymvip.features.plans.application.PlanService;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Consulta comercial del socio; no expone operaciones de administración. */
@RestController
@RequestMapping("/api/v1/member-app/plans")
@PreAuthorize("hasRole('CLIENTE')")
public class MemberPlanReadController {
    private final PlanService plans;
    private final com.gymvip.security.TenantScopeResolver scopes;

    public MemberPlanReadController(PlanService plans,com.gymvip.security.TenantScopeResolver scopes) { this.plans = plans; this.scopes=scopes; }

    public record AvailablePlan(UUID id, String name, String description, int durationDays,
                                BigDecimal pricePen, String benefits, String conditions) {
        static AvailablePlan from(PlanResponse plan) {
            return new AvailablePlan(plan.id(), plan.name(), plan.description(), plan.durationDays(),
                    plan.pricePen(), plan.benefits(), plan.conditions());
        }
    }

    @GetMapping
    public List<AvailablePlan> list(org.springframework.security.core.Authentication auth) {
        var organization=scopes.effectiveOrganizationId(scopes.resolveActor(auth),null);
        return plans.listPlans("ACTIVO",organization).stream()
                .filter(plan -> "ACTIVO".equalsIgnoreCase(plan.status()))
                .map(AvailablePlan::from).toList();
    }
}
