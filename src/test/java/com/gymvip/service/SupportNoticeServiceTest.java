package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.features.support.application.SupportNoticeService;
import com.gymvip.features.support.application.SupportTicketService;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SupportNoticeServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final TenantScopeResolver scope = mock(TenantScopeResolver.class);
    private final SupportTicketService tickets = mock(SupportTicketService.class);
    private final SupportNoticeService notices = new SupportNoticeService(jdbc, scope, tickets);
    private final String email = "staff@example.test";

    private Account actor(String role) {
        var actor = new Account(UUID.randomUUID(), email, "fixture", Set.of(role), "ACTIVO", false);
        when(scope.resolveActorByEmail(email)).thenReturn(actor);
        when(jdbc.queryForList(anyString(), eq(String.class), eq(actor.getId()))).thenReturn(List.of());
        return actor;
    }
    private Map<String, Object> ticket(UUID id, String date) {
        return Map.of("id", id, "subject", "No carga la pantalla", "status", "IN_PROGRESS", "description", "never-render-private-description", "updatedAt", Timestamp.from(Instant.parse(date)));
    }
    @Test void clientNeverQueriesTheStaffSupportSourceOrStoresReadReceipts() {
        actor("CLIENTE");
        assertTrue(notices.list(email).isEmpty());
        assertThrows(ResourceNotFoundException.class, () -> notices.markRead(email, "support:private:forged"));
        verifyNoInteractions(tickets);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }
    @Test void stableEventIdUsesAuthorizedTicketActivityAndNeverExposesDescriptions() {
        actor("RECEPCION"); UUID id = UUID.randomUUID();
        when(tickets.list(email)).thenReturn(List.of(ticket(id, "2026-11-30T04:00:00.123456Z")));
        var first = notices.list(email).getFirst();
        assertEquals(first.id(), notices.list(email).getFirst().id());
        assertTrue(first.id().startsWith("support:" + id + ":"));
        assertEquals("SOPORTE", first.category());
        assertFalse(first.archivable());
        assertFalse(first.message().contains("never-render"));
        when(tickets.list(email)).thenReturn(List.of(ticket(id, "2026-11-30T04:00:00.123457Z")));
        assertNotEquals(first.id(), notices.list(email).getFirst().id());
    }
    @Test void readIsAccountScopedAndRejectsStaleOrInvisibleEventIdentifiers() {
        var actor = actor("SUPER_ADMIN"); UUID id = UUID.randomUUID();
        when(tickets.list(email)).thenReturn(List.of(ticket(id, "2026-11-30T04:00:00Z")));
        var item = notices.list(email).getFirst();
        assertThrows(ResourceNotFoundException.class, () -> notices.markRead(email, "support:" + UUID.randomUUID() + ":forged"));
        notices.markRead(email, item.id());
        verify(jdbc).update(contains("INSERT INTO staff_inbox_reads"), any(UUID.class), eq(actor.getId()), eq(item.id()));
        when(jdbc.queryForList(anyString(), eq(String.class), eq(actor.getId()))).thenReturn(List.of(item.id()));
        assertTrue(notices.list(email).getFirst().isRead());
        when(tickets.list(email)).thenReturn(List.of(ticket(id, "2026-11-30T05:00:00Z")));
        assertThrows(ResourceNotFoundException.class, () -> notices.markRead(email, item.id()));
    }
}
