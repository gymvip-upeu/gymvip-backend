package com.gymvip.service;

import com.gymvip.entity.Plan;
import com.gymvip.features.plans.application.impl.PlanServiceImpl;
import com.gymvip.features.plans.dto.UpdatePlanRequest;
import com.gymvip.features.plans.mapper.PlanMapper;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.repository.PlanRepository;
import com.gymvip.repository.PlanVersionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlanTenantServiceTest {
    private final PlanRepository plans = mock(PlanRepository.class);
    private final PlanServiceImpl service = new PlanServiceImpl(plans, mock(PlanVersionRepository.class),
            mock(PlanMapper.class), mock(AuditService.class));

    @Test void listQueriesOnlyTheSelectedCompany() {
        UUID company = UUID.randomUUID();
        when(plans.findByOrganizationId(company)).thenReturn(List.of());
        assertEquals(List.of(), service.listPlans(null, company));
        verify(plans).findByOrganizationId(company);
        verify(plans, never()).findAll();
    }

    @Test void updateCannotMoveOrEditAnotherCompanyPlan() {
        UUID id=UUID.randomUUID(), company=UUID.randomUUID();
        Plan foreign = new Plan(id,"Plan de otra empresa",null,30,BigDecimal.TEN,null,"ACTIVO",1);
        foreign.setOrganizationId(UUID.randomUUID());
        when(plans.findById(id)).thenReturn(Optional.of(foreign));
        assertThrows(AccessDeniedException.class, () -> service.updatePlan(id,
                new UpdatePlanRequest("Cambio",null,30,BigDecimal.ONE,null),"admin@example.com",company));
        verify(plans,never()).save(any());
    }

    @Test void unknownOwnershipIsNotAssumedToBeTheSelectedCompany() {
        UUID id=UUID.randomUUID(), company=UUID.randomUUID();
        Plan legacy = new Plan(id,"Histórico sin atribuir",null,30,BigDecimal.TEN,null,"ACTIVO",1);
        when(plans.findById(id)).thenReturn(Optional.of(legacy));
        assertThrows(com.gymvip.exception.PlanNotFoundException.class, () -> service.getPlanById(id,company));
    }
}
