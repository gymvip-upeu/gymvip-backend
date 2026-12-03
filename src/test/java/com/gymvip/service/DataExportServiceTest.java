package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.model.DataImportPolicy;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.DataExportRepository;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DataExportServiceTest {
    final AccountRepository accounts=mock(AccountRepository.class);
    final TenantScopeResolver tenants=mock(TenantScopeResolver.class);
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final DataExportRepository repository=mock(DataExportRepository.class);
    final AuditService audit=mock(AuditService.class);
    final DataExportService service=new DataExportService(accounts,tenants,jdbc,repository,audit);
    final UUID org=UUID.randomUUID(),site=UUID.randomUUID();
    final String email="synthetic@example.test";
    Account actor(String role) {
        Account actor=new Account();actor.setId(UUID.randomUUID());actor.setEmail(email);actor.setStatus("ACTIVO");
        actor.setOrganizationId(org);actor.setPrimaryBranchId(site);actor.setRoles(Set.of(role));
        when(accounts.findByEmailIgnoreCase(email)).thenReturn(Optional.of(actor));
        when(tenants.effectiveOrganizationId(actor,null)).thenReturn(org);
        when(jdbc.queryForObject(anyString(),eq(Integer.class),any(UUID.class))).thenReturn(1);
        when(jdbc.queryForObject(anyString(),eq(Integer.class),any(UUID.class),any(UUID.class))).thenReturn(1);
        when(repository.members(any(),anyInt(),anyInt())).thenReturn(List.of());
        return actor;
    }
    @Test void directServiceCannotBypassRoleOrTenantPolicy() {
        for(String role:List.of("CLIENTE","RECEPCION","CONTADOR","AUDITOR","SOPORTE_PLATAFORMA")) {
            actor(role);
            assertThrows(AccessDeniedException.class,()->service.members(email,"EMPRESA",org,null,0,100));
        }
        actor("GERENTE_SEDE");
        assertThrows(AccessDeniedException.class,()->service.members(email,"SEDE",org,UUID.randomUUID(),0,100));
        assertThrows(AccessDeniedException.class,()->service.members(email,"EMPRESA",org,null,0,100));
        assertThrows(AccessDeniedException.class,()->service.members(email,"SEDE",UUID.randomUUID(),site,0,100));
        verifyNoInteractions(repository,audit);
    }
    @Test void capControlsSqlLimitNavigationAndRejectsOverflowBeforeDataQuery() {
        actor("ADMIN_EMPRESA");when(repository.count(any())).thenReturn(10002L);
        var page=service.members(email,"EMPRESA",org,null,49,200);
        assertEquals(50,page.totalPages());assertEquals(10002,page.totalElements());
        assertTrue(page.capped());assertFalse(page.hasNext());
        verify(repository).members(new DataImportPolicy.Scope(false,true,org,null),200,9800);
        for(int value:List.of(-1,50,Integer.MAX_VALUE))
            assertThrows(IllegalArgumentException.class,()->service.members(email,"EMPRESA",org,null,value,200));
        verify(repository,times(1)).count(any());
    }
    @Test void auditFailurePreventsReturningDataAndInactiveAccountNeverQueriesExports() {
        Account actor=actor("ADMIN_EMPRESA");
        doThrow(new IllegalStateException("Audit unavailable")).when(audit).recordEvent(anyString(),eq("EXPORT_MEMBERS_PAGE"),eq("DataExport"),isNull(),anyString());
        assertThrows(IllegalStateException.class,()->service.members(email,"EMPRESA",org,null,0,100));
        clearInvocations(repository);actor.setStatus("INACTIVO");
        assertThrows(AccessDeniedException.class,()->service.members(email,"EMPRESA",org,null,0,100));
        verifyNoInteractions(repository);
    }
    @Test void explicitGlobalScopeDoesNotInheritPlatformPersonalCompany() {
        actor("SUPER_ADMIN");service.members(email,"GLOBAL_MULTIEMPRESA",null,null,0,100);
        verify(repository).members(new DataImportPolicy.Scope(true,true,null,null),100,0);
        assertThrows(IllegalArgumentException.class,()->service.members(email,null,null,null,0,100));
        assertThrows(IllegalArgumentException.class,()->service.members(email,"GLOBAL_MULTIEMPRESA",org,null,0,100));
    }
}
