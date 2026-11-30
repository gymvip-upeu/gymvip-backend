package com.gymvip.service;

import com.gymvip.exception.ClientNotFoundException;
import com.gymvip.features.memberships.application.CoverageService;
import com.gymvip.repository.CoverageRepository;
import com.gymvip.security.TenantScopeResolver.OperationalScope;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CoverageIndividualScopeTest {
    @Test void operationalVerificationUsesScopeForBothPersonalAndPaidData() {
        var repository = mock(CoverageRepository.class);
        var service = new CoverageService(repository, Clock.systemUTC(), 7);
        var scope = new OperationalScope(UUID.randomUUID(), UUID.randomUUID());
        UUID id = UUID.randomUUID();
        when(repository.clients(id, "", scope)).thenReturn(List.of());
        when(repository.paid(id, scope)).thenReturn(List.of());
        assertThrows(ClientNotFoundException.class, () -> service.verify(id, scope));
        verify(repository).clients(id, "", scope);
        verify(repository).paid(id, scope);
        verify(repository, never()).clients(id, "");
        verify(repository, never()).paid(id);
    }

    @Test void authenticatedSelfServiceRetainsTheInternalUnscopedMethod() {
        var repository = mock(CoverageRepository.class);
        var service = new CoverageService(repository, Clock.systemUTC(), 7);
        UUID id = UUID.randomUUID();
        when(repository.clients(id, "")).thenReturn(List.of(new CoverageRepository.ClientRow(id, "SC-1", "Socio", null, "ACTIVO", null)));
        when(repository.paid(id)).thenReturn(List.of());
        assertEquals(id, service.verify(id).clientId());
        verify(repository).clients(id, "");
        verify(repository).paid(id);
    }
}
