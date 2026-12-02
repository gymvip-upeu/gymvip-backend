package com.gymvip.service;

import com.gymvip.dto.ClientResponse;
import com.gymvip.dto.RegisterClientRequest;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.*;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class MemberRegistrationBranchTest {
    @Test void selectedBranchReachesClientCreationInsteadOfLegacyNullBranch(){
        var clients=mock(ClientService.class);var jdbc=mock(JdbcTemplate.class);
        var service=new MemberWorkspaceService(jdbc,clients,mock(CoverageService.class),mock(AuditService.class),mock(PasswordEncoder.class),Clock.systemUTC());
        ReflectionTestUtils.setField(service,"em",mock(jakarta.persistence.EntityManager.class));
        var input=new RegisterClientRequest("Socio","QA",LocalDate.of(1990,1,1),"PE","DNI","12345678","999888777","qa@example.test");
        var request=new MemberWorkspaceService.Registration(input,"Notas QA",false);UUID branch=UUID.randomUUID(),id=UUID.randomUUID();
        ClientResponse created=mock(ClientResponse.class);when(created.id()).thenReturn(id);
        when(clients.registerClient(input,"operator",branch)).thenReturn(created);
        assertSame(created,service.register(request,"operator",branch).client());
        verify(clients).registerClient(input,"operator",branch);verify(clients,never()).registerClient(any(),anyString());
        verify(jdbc).update("UPDATE clients SET notes=? WHERE id=?","Notas QA",id);
    }
}
