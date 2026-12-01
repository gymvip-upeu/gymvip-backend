package com.gymvip.service.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.exception.ClientNotFoundException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.service.ClientService;
import com.gymvip.controller.MembershipPaymentLinkController;
import com.gymvip.service.MembershipPaymentLinkService;
import com.gymvip.service.MembershipServiceImpl;
import com.gymvip.dto.MembershipQuoteRequest;
import com.gymvip.service.SupplementPaymentLinkService;
import com.gymvip.integration.CulqiClient;
import com.gymvip.service.MembershipFinancialService;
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
