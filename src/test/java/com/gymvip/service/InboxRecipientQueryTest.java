package com.gymvip.service;

import com.gymvip.features.members.application.MemberWorkspaceService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Clock;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Guards the SQL boundary shared by list/count/read; PostgreSQL fixtures cover actual rows. */
class InboxRecipientQueryTest {
    @Test void everyAnnouncementQueryCarriesPlatformAndBranchRecipientRestrictions() {
        var jdbc=mock(JdbcTemplate.class);
        var account=UUID.randomUUID();
        when(jdbc.queryForObject(anyString(),eq(UUID.class),any())).thenReturn(account);
        var service=new MemberWorkspaceService(jdbc,mock(com.gymvip.features.members.application.ClientService.class),null,null,null,Clock.systemUTC());
        service.listGeneralAnnouncements("platform@example.test");
        service.unreadInboxCount("platform@example.test");
        assertThrows(com.gymvip.exception.ResourceNotFoundException.class,
                ()->service.markGeneralAnnouncementRead("platform@example.test",UUID.randomUUID().toString()));
        service.listInbox(account);
        var announcementQueries=mockingDetails(jdbc).getInvocations().stream()
                .map(call->call.getArguments()[0]).filter(String.class::isInstance).map(String.class::cast)
                .filter(sql->sql.contains("FROM gym_announcements")).toList();
        assertEquals(4,announcementQueries.size());
        for(String sql:announcementQueries) {
            assertTrue(sql.contains("'SUPER_ADMIN','SOPORTE_PLATAFORMA'"),"Platform roles must be excluded from gym recipients");
            assertTrue(sql.contains("draft_branch_id"),"Branch-scoped announcements need recipient branch authorization");
            assertTrue(sql.contains("primary_branch_id"),"Branch must come from recipient assignment");
        }
    }
}
