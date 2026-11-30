package com.gymvip.controller;

import com.gymvip.features.memberships.api.MemberPlanReadController;
import com.gymvip.features.plans.dto.PlanResponse;
import com.gymvip.features.plans.application.PlanService;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MemberPlanReadControllerTest {
    @Test void exposesOnlyActivePlansAndTheirCommercialFields() {
        PlanService service = mock(PlanService.class);
        var scopes=mock(com.gymvip.security.TenantScopeResolver.class);
        var auth=mock(org.springframework.security.core.Authentication.class);
        var actor=mock(com.gymvip.entity.Account.class);
        UUID organization=UUID.randomUUID();
        when(scopes.resolveActor(auth)).thenReturn(actor);
        when(scopes.effectiveOrganizationId(actor,null)).thenReturn(organization);
        UUID id = UUID.randomUUID();
        when(service.listPlans("ACTIVO",organization)).thenReturn(List.of(
                new PlanResponse(id, "Mensual", "Acceso", 30, new BigDecimal("120.00"), "Sala", "ACTIVO", 1, null, null, "Consultar recepción"),
                new PlanResponse(UUID.randomUUID(), "Archivado", "", 90, BigDecimal.ONE, "", "INACTIVO", 1, null, null, "")));
        var result = new MemberPlanReadController(service,scopes).list(auth);
        assertEquals(1, result.size());
        assertEquals(id, result.getFirst().id());
        assertEquals(new BigDecimal("120.00"), result.getFirst().pricePen());
        assertEquals(30, result.getFirst().durationDays());
        verify(service).listPlans("ACTIVO",organization);
    }
}
