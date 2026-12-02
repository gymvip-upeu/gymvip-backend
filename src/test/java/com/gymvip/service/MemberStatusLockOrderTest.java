package com.gymvip.service;

import com.gymvip.exception.ClientNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.time.Clock;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MemberStatusLockOrderTest {
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final ClientService clients=mock(ClientService.class);
    final AuditService audit=mock(AuditService.class);
    final MemberWorkspaceService workspace=new MemberWorkspaceService(jdbc,clients,mock(CoverageService.class),audit,mock(PasswordEncoder.class),Clock.systemUTC());
    final UUID client=UUID.randomUUID(),account=UUID.randomUUID();
    @SuppressWarnings("unchecked")
    @Test void statusAcquiresAccountBeforeClientEvenWithoutController(){
        when(jdbc.query(contains("FROM accounts"),any(RowMapper.class),eq(client))).thenReturn(List.of(account));
        when(jdbc.query(contains("IS NOT DISTINCT FROM"),any(RowMapper.class),eq(client),eq(account))).thenReturn(List.of(client));
        when(jdbc.update(anyString(),any(Object[].class))).thenReturn(1);
        workspace.status(client,new MemberWorkspaceService.StatusChange("INACTIVO",0L),"operator");
        var order=inOrder(jdbc);
        order.verify(jdbc).query(contains("FOR UPDATE OF a"),any(RowMapper.class),eq(client));
        order.verify(jdbc).query(contains("IS NOT DISTINCT FROM"),any(RowMapper.class),eq(client),eq(account));
        order.verify(jdbc).update(startsWith("UPDATE clients SET status="),eq("INACTIVO"),any(),eq(client),eq(0L));
    }
    @SuppressWarnings("unchecked")
    @Test void changedAccountBindingDoesNotModifyStatusOrRevokeSessionsOfNewOwner(){
        when(jdbc.query(contains("FROM accounts"),any(RowMapper.class),eq(client))).thenReturn(List.of(account));
        assertThrows(ClientNotFoundException.class,()->workspace.status(client,new MemberWorkspaceService.StatusChange("INACTIVO",0L),"operator"));
        verify(jdbc,never()).update(anyString(),any(Object[].class));verifyNoInteractions(audit,clients);
    }
}
