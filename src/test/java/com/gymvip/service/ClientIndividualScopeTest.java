package com.gymvip.service;

import com.gymvip.entity.Client;
import com.gymvip.exception.ClientNotFoundException;
import com.gymvip.features.members.application.impl.ClientServiceImpl;
import com.gymvip.features.members.mapper.ClientMapper;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.repository.ClientRepository;
import com.gymvip.repository.DocumentRepository;
import com.gymvip.security.TenantScopeResolver.OperationalScope;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClientIndividualScopeTest {
    @Test void personalDetailsAreMappedOnlyFromTheScopedLookup() {
        var repository = mock(ClientRepository.class);
        var mapper = spy(new ClientMapper());
        var service = new ClientServiceImpl(repository, mock(DocumentRepository.class), mapper, mock(AuditService.class));
        var scope = new OperationalScope(UUID.randomUUID(), UUID.randomUUID());
        UUID id = UUID.randomUUID();
        Client client = new Client(id, "SC-LOCAL", "Socio", "Local", LocalDate.of(1990, 1, 1), null, null, "ACTIVO");
        when(repository.findByIdInCompany(id, scope.organizationId(), scope.branchId())).thenReturn(Optional.of(client));
        when(repository.findByMemberCodeInCompany("SC-LOCAL", scope.organizationId(), scope.branchId())).thenReturn(Optional.of(client));
        assertEquals(id, service.getClientById(id, scope).id());
        assertEquals(id, service.getClientByMemberCode("SC-LOCAL", scope).id());
        verify(repository, never()).findById(id);
        verify(repository, never()).findByMemberCode("SC-LOCAL");
    }

    @Test void outOfScopeReadsReturnNotFoundWithoutMappingPersonalData() {
        var repository = mock(ClientRepository.class);
        var mapper = mock(ClientMapper.class);
        var service = new ClientServiceImpl(repository, mock(DocumentRepository.class), mapper, mock(AuditService.class));
        var scope = new OperationalScope(UUID.randomUUID(), UUID.randomUUID());
        UUID id = UUID.randomUUID();
        assertThrows(ClientNotFoundException.class, () -> service.getClientById(id, scope));
        assertThrows(ClientNotFoundException.class, () -> service.getClientByMemberCode("SC-FOREIGN", scope));
        verifyNoInteractions(mapper);
        verify(repository, never()).findById(id);
        verify(repository, never()).findByMemberCode("SC-FOREIGN");
    }
}
