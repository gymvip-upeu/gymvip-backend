package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.List;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AffiliationNoticeServiceTest {
    @Test void enterpriseAndSupportAccountsCannotReadOrCountPlatformApplications() {
        for(String role: List.of("ADMIN_EMPRESA","GERENTE_SEDE","CLIENTE","SOPORTE_PLATAFORMA")) {
            var jdbc=mock(JdbcTemplate.class);var scope=mock(TenantScopeResolver.class);
            var actor=new Account();actor.setRoles(Set.of(role));actor.setStatus("ACTIVO");
            when(scope.resolveActorByEmail("qa@example.test")).thenReturn(actor);
            var notices=new AffiliationNoticeService(jdbc,scope);
            assertTrue(notices.list("qa@example.test",false).isEmpty());
            assertEquals(0,notices.unreadCount("qa@example.test"));
            verifyNoInteractions(jdbc);
        }
    }
    @Test void eventIdentityPreservesEveryPostgresMicrosecond() {
        var id=java.util.UUID.randomUUID();
        var a=java.time.Instant.parse("2026-12-01T12:00:00.000001Z");
        var b=java.time.Instant.parse("2026-12-01T12:00:00.000002Z");
        assertNotEquals(AffiliationNoticeService.eventId(id,a),AffiliationNoticeService.eventId(id,b));
    }
}
