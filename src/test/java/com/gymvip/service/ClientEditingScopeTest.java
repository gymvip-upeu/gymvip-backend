package com.gymvip.service;

import com.gymvip.exception.ClientNotFoundException;
import com.gymvip.features.members.application.ClientEditingService;
import com.gymvip.features.members.dto.UpdateClientRequest;
import com.gymvip.features.members.mapper.ClientMapper;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.repository.ClientRepository;
import com.gymvip.security.TenantScopeResolver.OperationalScope;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Clock;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class ClientEditingScopeTest {
    @Test void foreignClientCannotBeEditedOrHaveAuditHistoryRead() {
        var clients = mock(ClientRepository.class);
        var jdbc = mock(JdbcTemplate.class);
        var mapper = mock(ClientMapper.class);
        var audit = mock(AuditService.class);
        var service = new ClientEditingService(clients, mapper, jdbc, audit, Clock.systemUTC());
        var scope = new OperationalScope(UUID.randomUUID(), UUID.randomUUID());
        UUID id = UUID.randomUUID();
        var input = new UpdateClientRequest("Socio", "Local", "PE", "DNI", "12345678", null, null, 0L);
        assertThrows(ClientNotFoundException.class, () -> service.update(id, input, "actor@example.test", scope));
        assertThrows(ClientNotFoundException.class, () -> service.history(id, 0, 20, scope));
        verify(clients, times(2)).findByIdInCompany(id, scope.organizationId(), scope.branchId());
        verify(clients, never()).findById(id);
        verify(clients, never()).existsById(id);
        verifyNoInteractions(jdbc, mapper, audit);
    }
}
