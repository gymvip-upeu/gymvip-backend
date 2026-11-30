package com.gymvip.service;

import com.gymvip.features.members.application.MemberWorkspaceService;
import com.gymvip.features.support.application.SupportNoticeService;
import com.gymvip.features.support.application.SupportTicketService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class InboxUnreadCountIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MemberWorkspaceService inbox;
    @Autowired SupportNoticeService notices;
    @Autowired SupportTicketService tickets;
    @Autowired Clock clock;

    private record Actor(UUID id, UUID company, UUID branch, String email) {}
    private Actor actor(String role) {
        UUID company = UUID.randomUUID(), branch = UUID.randomUUID(), id = UUID.randomUUID();
        String email = id + "@example.test";
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,?)", company, company.toString(), "Avisos QA");
        jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,?)", branch, company, branch.toString(), "Sede QA");
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id) VALUES (?,?,?,?,?)", id, email, "unused-in-test", company, branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)", id, role);
        return new Actor(id, company, branch, email);
    }
    private UUID announcement(Actor actor, String category, String audience, int ageDays) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO gym_announcements(id,title,message,category,target_audience,organization_id,created_at_utc)
                VALUES (?,?,?,?,?,?,?)
                """, id, "Aviso de prueba", "Contenido de prueba", category, audience, actor.company(), Timestamp.from(clock.instant().minus(Duration.ofDays(ageDays))));
        return id;
    }
    @Test void countUsesFullVisibleDatasetAndRespectsAudienceReadsArchivesAndRetention() {
        Actor staff = actor("ADMIN_EMPRESA");
        UUID read = announcement(staff, "COMUNICADO", "TODOS", 0);
        UUID archived = announcement(staff, "COMUNICADO", "STAFF", 0);
        for (int index = 0; index < 128; index++) announcement(staff, "COMUNICADO", "TODOS", 0);
        announcement(staff, "COMUNICADO", "TODOS", 31);
        announcement(staff, "SEGURIDAD", "TODOS", 31);
        announcement(staff, "COMUNICADO", "SOCIOS", 0);
        announcement(actor("ADMIN_EMPRESA"), "COMUNICADO", "TODOS", 0);
        jdbc.update("INSERT INTO staff_inbox_reads(id,account_id,item_id) VALUES (?,?,?)", UUID.randomUUID(), staff.id(), read.toString());
        jdbc.update("INSERT INTO inbox_archives(account_id,item_id) VALUES (?,?)", staff.id(), archived.toString());
        assertEquals(129, inbox.unreadInboxCount(staff.email()));
        assertTrue(inbox.inboxForAccount(staff.email(), false).size() < 129, "Preview window must not cap the badge count");
    }
    @Test void supportReadCountIsPersistentAndSeparateForEachAuthorizedAccount() {
        Actor reporter = actor("ADMIN_EMPRESA");
        UUID id = (UUID) tickets.create(reporter.email(), UUID.randomUUID(), "No carga la agenda", "La agenda no muestra las reservas del día.").get("id");
        assertEquals(1, notices.unreadCount(reporter.email()));
        var first = notices.list(reporter.email()).getFirst();
        notices.markRead(reporter.email(), first.id());
        assertEquals(0, notices.unreadCount(reporter.email()));
        assertTrue(notices.list(reporter.email()).getFirst().isRead());
        tickets.reply(reporter.email(), id, UUID.randomUUID(), "Añadimos información para el diagnóstico.");
        // PostgreSQL NOW() is fixed for this test's surrounding transaction.
        jdbc.update("UPDATE platform_support_tickets SET updated_at=updated_at+INTERVAL '1 microsecond' WHERE id=?", id);
        assertEquals(1, notices.unreadCount(reporter.email()));
        assertNotEquals(first.id(), notices.list(reporter.email()).getFirst().id());
        assertEquals(0, notices.unreadCount(actor("ADMIN_EMPRESA").email()));
        assertEquals(0, notices.unreadCount(actor("CLIENTE").email()));
    }
}
