package com.gymvip.service.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.exception.ClientNotFoundException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.features.members.application.ClientService;
import com.gymvip.features.memberships.api.MembershipPaymentLinkController;
import com.gymvip.features.memberships.application.MembershipPaymentLinkService;
import com.gymvip.features.memberships.application.impl.MembershipServiceImpl;
import com.gymvip.features.memberships.dto.MembershipQuoteRequest;
import com.gymvip.features.orders.application.SupplementPaymentLinkService;
import com.gymvip.features.payments.application.CulqiClient;
import com.gymvip.features.payments.application.MembershipFinancialService;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Clock;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MembershipPaymentLinkScopeTest {
    @Test void foreignStatusIsRejectedBeforeExpiryOrProviderSideEffects() {
        var jdbc = mock(JdbcTemplate.class);
        var culqi = mock(CulqiClient.class);
        var memberships = mock(MembershipServiceImpl.class);
        var service = new MembershipPaymentLinkService(jdbc, memberships, culqi, new ObjectMapper(), Clock.systemUTC(),
                mock(TransactionTemplate.class), mock(MembershipFinancialService.class));
        var scope = new TenantScopeResolver.OperationalScope(UUID.randomUUID(), UUID.randomUUID());
        UUID id = UUID.randomUUID();
        assertThrows(ResourceNotFoundException.class, () -> service.status(id, scope));
        verify(jdbc).queryForList(anyString(), eq(UUID.class), eq(TenantScopeResolver.DEFAULT_BRANCH_ID),
                eq(id), eq(scope.organizationId()), eq(scope.branchId()), eq(scope.branchId()), eq(TenantScopeResolver.DEFAULT_ORG_ID));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(culqi, memberships);
    }

    @Test void createAuthorizesTheClientBeforeCallingThePaymentService() {
        var service = mock(MembershipPaymentLinkService.class);
        var clients = mock(ClientService.class);
        var scopes = mock(TenantScopeResolver.class);
        var controller = new MembershipPaymentLinkController(service, mock(SupplementPaymentLinkService.class), clients, scopes);
        var auth = new UsernamePasswordAuthenticationToken("operator@example.test", "unused");
        var scope = new TenantScopeResolver.OperationalScope(UUID.randomUUID(), UUID.randomUUID());
        var request = new MembershipPaymentLinkService.CreateRequest(UUID.randomUUID(), UUID.randomUUID(), MembershipQuoteRequest.Operation.ENROLL);
        when(scopes.operationalScope(auth, scope.organizationId(), scope.branchId())).thenReturn(scope);
        when(clients.getClientById(request.clientId(), scope)).thenThrow(new ClientNotFoundException("Cliente no encontrado."));
        assertThrows(ClientNotFoundException.class, () -> controller.create(request, auth, scope.organizationId(), scope.branchId()));
        verifyNoInteractions(service);
    }
}
