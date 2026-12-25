package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.Mockito.*;

class ScopedCommunicationsHistoryTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final TenantScopeResolver scopes = mock(TenantScopeResolver.class);
    private final Account actor = mock(Account.class);
    private final org.springframework.security.core.Authentication auth =
            new UsernamePasswordAuthenticationToken("operator@example.test", null);
    private final UUID company = UUID.randomUUID(), branch = UUID.randomUUID();

    private ScopedCommunicationsHistory service(String role) {
        when(scopes.resolveActor(auth)).thenReturn(actor);
        when(actor.getRoles()).thenReturn(Set.of(role));
        return new ScopedCommunicationsHistory(jdbc, scopes);
    }

    @Test void aClientCannotReadStaffHistoryEvenWithForgedAuthorities() {
        var service = service("CLIENTE");
        assertThrows(AccessDeniedException.class, () -> service.list(auth, null, null, null, null, "", 0, 20));
        verifyNoInteractions(jdbc);
    }

    @Test void companyAndBranchAreAlwaysBoundInBothQueries() {
        var service = service("RECEPCION");
        when(scopes.operationalScopeForActor(actor, company, branch))
                .thenReturn(new TenantScopeResolver.OperationalScope(company, branch));
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(1L);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
        var result = service.list(auth, company, branch, "FALLIDO", "WHATSAPP", "Ana", 0, 20);
        assertEquals(1L, result.get("totalElements"));
        verify(jdbc).queryForObject(argThat(sql -> sql.contains("d.dispatch_organization_id = ?") && sql.contains("d.dispatch_branch_id = ?")),
                eq(Long.class), aryEq(new Object[]{company, branch, branch, "FALLIDO", "FALLIDO", "WHATSAPP", "WHATSAPP", "Ana"}));
        verify(jdbc).queryForList(argThat(sql -> sql.contains("d.dispatch_organization_id = ?") && sql.contains("false AS \"canRetry\"")),
                aryEq(new Object[]{company, branch, branch, "FALLIDO", "FALLIDO", "WHATSAPP", "WHATSAPP", "Ana", 20, 0L}));
    }

    @Test void crossCompanyOrBranchRejectionDoesNotReadAnyMessages() {
        var service = service("ADMIN_EMPRESA");
        when(scopes.operationalScopeForActor(actor, company, branch)).thenThrow(new AccessDeniedException("scope"));
        assertThrows(AccessDeniedException.class, () -> service.list(auth, company, branch, null, null, "", 0, 20));
        verifyNoInteractions(jdbc);
    }

    @Test void platformWithoutExplicitCompanyNeverReadsDefaultCompany() {
        var service = service("SUPER_ADMIN");
        when(scopes.operationalScopeForActor(actor, null, null)).thenThrow(new IllegalArgumentException("choose company"));
        assertThrows(IllegalArgumentException.class, () -> service.list(auth, null, null, null, null, "", 0, 20));
        verifyNoInteractions(jdbc);
    }

    @Test void invalidFiltersNeverQueryHistory() {
        var service = service("GERENTE_SEDE");
        when(scopes.operationalScopeForActor(actor, company, branch))
                .thenReturn(new TenantScopeResolver.OperationalScope(company, branch));
        assertThrows(IllegalArgumentException.class, () -> service.list(auth, company, branch, "bogus", null, "", 0, 20));
        assertThrows(IllegalArgumentException.class, () -> service.list(auth, company, branch, null, null, "", 0, 101));
        verifyNoInteractions(jdbc);
    }
}
