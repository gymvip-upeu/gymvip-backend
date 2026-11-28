package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import com.gymvip.repository.MemberPlanRequestRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MemberPlanRequestServiceTest {
    @Mock MemberPlanRequestRepository requests;
    @Mock MemberWorkspaceService members;
    @Mock AuditService audit;

    private MemberPlanRequestService service() {
        return new MemberPlanRequestService(requests, members, audit);
    }

    @Test
    void registersOnlyOnePendingRequestForTheMemberAndAuditsCreation() {
        String email = "member@example.test";
        UUID clientId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        var plan = new MemberPlanRequestRepository.PlanRow(planId, "VIP Mensual", 30, new BigDecimal("120.00"));
        var saved = new MemberPlanRequestRepository.RequestRow(UUID.randomUUID(), planId, plan.name(), 30,
                plan.pricePen(), "PENDIENTE", OffsetDateTime.parse("2026-11-28T18:00:00Z"));
        when(members.ownClient(email)).thenReturn(clientId);
        when(requests.findActivePlanForRequest(planId)).thenReturn(Optional.of(plan));
        when(requests.findPendingForClient(clientId)).thenReturn(Optional.empty());
        when(requests.insertPending(clientId, plan)).thenReturn(Optional.of(saved));

        var result = service().submitForMember(email, planId);

        assertTrue(result.created());
        assertEquals(saved.id(), result.request().id());
        assertEquals("PENDIENTE", result.request().status());
        verify(audit).recordEvent(email, "REQUEST_MEMBERSHIP_PLAN", "MembershipPlanRequest", saved.id().toString(), plan.name());
    }

    @Test
    void repeatedRequestForSamePlanReturnsExistingRequestWithoutCreatingAnother() {
        String email = "member@example.test";
        UUID clientId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        var plan = new MemberPlanRequestRepository.PlanRow(planId, "VIP Mensual", 30, new BigDecimal("120.00"));
        var pending = new MemberPlanRequestRepository.RequestRow(UUID.randomUUID(), planId, plan.name(), 30,
                plan.pricePen(), "PENDIENTE", OffsetDateTime.parse("2026-11-28T18:00:00Z"));
        when(members.ownClient(email)).thenReturn(clientId);
        when(requests.findActivePlanForRequest(planId)).thenReturn(Optional.of(plan));
        when(requests.findPendingForClient(clientId)).thenReturn(Optional.of(pending));

        var result = service().submitForMember(email, planId);

        assertFalse(result.created());
        assertEquals(pending.id(), result.request().id());
        verify(requests, never()).insertPending(any(), any());
        verifyNoInteractions(audit);
    }

    @Test
    void memberCannotQueueAnotherPlanWhileARequestIsPending() {
        String email = "member@example.test";
        UUID clientId = UUID.randomUUID();
        UUID selectedPlanId = UUID.randomUUID();
        var plan = new MemberPlanRequestRepository.PlanRow(selectedPlanId, "VIP Anual", 365, new BigDecimal("990.00"));
        var pending = new MemberPlanRequestRepository.RequestRow(UUID.randomUUID(), UUID.randomUUID(), "VIP Mensual", 30,
                new BigDecimal("120.00"), "PENDIENTE", OffsetDateTime.parse("2026-11-28T18:00:00Z"));
        when(members.ownClient(email)).thenReturn(clientId);
        when(requests.findActivePlanForRequest(selectedPlanId)).thenReturn(Optional.of(plan));
        when(requests.findPendingForClient(clientId)).thenReturn(Optional.of(pending));

        assertThrows(ConflictException.class, () -> service().submitForMember(email, selectedPlanId));
        verify(requests, never()).insertPending(any(), any());
    }
}
