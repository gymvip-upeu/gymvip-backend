package com.gymvip.service;

import com.gymvip.features.members.application.MemberWorkspaceService;
import com.gymvip.features.support.application.SupportNoticeService;
import com.gymvip.features.support.application.SupportTicketService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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

    @ParameterizedTest
    @ValueSource(strings={"SUPER_ADMIN","SOPORTE_PLATAFORMA"})
    void platformAccountsNeverReceiveOrAcknowledgeGymOperations(String role) {
        Actor platform=actor(role);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?, 'RECEPCION')",platform.id());
        UUID everyone=announcement(platform,"COMUNICADO","TODOS",0);
        UUID staff=announcement(platform,"SEGURIDAD","STAFF",0);
        assertTrue(inbox.inboxForAccount(platform.email(),false).isEmpty());
        assertEquals(0,inbox.unreadInboxCount(platform.email()));
        for(UUID notice:new UUID[]{everyone,staff}) {
            assertThrows(com.gymvip.exception.ResourceNotFoundException.class,()->inbox.markGeneralAnnouncementRead(platform.email(),notice.toString()));
            assertThrows(com.gymvip.exception.ResourceNotFoundException.class,()->inbox.archiveInboxItem(platform.email(),notice.toString()));
        }
        assertThrows(com.gymvip.exception.ResourceNotFoundException.class,()->inbox.markGeneralAnnouncementRead(platform.email(),"ann-welcome"));
    }

    @ParameterizedTest
    @ValueSource(strings={"GERENTE_SEDE","ENTRENADOR","RECEPCION","CAJERO","INVENTARIO","COMPRAS","ENTRENADOR_JEFE","MARKETING","ATENCION_CLIENTE","MANTENIMIENTO","CLIENTE"})
    void branchRecipientsCannotListCountReadOrArchiveAnotherBranch(String role) {
        Actor recipient=actor(role);
        UUID otherBranch=UUID.randomUUID();
        jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,'Otra sede')",otherBranch,recipient.company(),otherBranch.toString());
        if(role.equals("CLIENTE")) jdbc.update("INSERT INTO clients(id,first_name,last_name,birth_date,account_id,branch_id) VALUES (?,'Socio','QA','1990-01-01',?,?)",UUID.randomUUID(),recipient.id(),recipient.branch());
        String audience=role.equals("CLIENTE")?"TODOS":"STAFF";
        UUID own=announcement(recipient,"COMUNICADO",audience,0);
        UUID foreign=announcement(recipient,"COMUNICADO",audience,0);
        jdbc.update("UPDATE gym_announcements SET draft_branch_id=? WHERE id=?",recipient.branch(),own);
        jdbc.update("UPDATE gym_announcements SET draft_branch_id=? WHERE id=?",otherBranch,foreign);
        assertEquals(java.util.List.of(own.toString()),inbox.inboxForAccount(recipient.email(),false).stream().map(MemberWorkspaceService.MemberInboxItem::id).toList());
        assertEquals(1,inbox.unreadInboxCount(recipient.email()));
        if(role.equals("CLIENTE")) {
            UUID client=inbox.ownClient(recipient.email());
            assertThrows(com.gymvip.exception.ResourceNotFoundException.class,()->inbox.markInboxRead(client,foreign.toString()));
            inbox.markInboxRead(client,own.toString());
        } else {
            assertThrows(com.gymvip.exception.ResourceNotFoundException.class,()->inbox.markGeneralAnnouncementRead(recipient.email(),foreign.toString()));
            inbox.markGeneralAnnouncementRead(recipient.email(),own.toString());
        }
        assertThrows(com.gymvip.exception.ResourceNotFoundException.class,()->inbox.archiveInboxItem(recipient.email(),foreign.toString()));
        assertEquals(0,inbox.unreadInboxCount(recipient.email()));
        inbox.archiveInboxItem(recipient.email(),own.toString());
        assertEquals(java.util.List.of(own.toString()),inbox.inboxForAccount(recipient.email(),true).stream().map(MemberWorkspaceService.MemberInboxItem::id).toList());
    }

    @ParameterizedTest
    @ValueSource(strings={"ADMIN_EMPRESA","ADMIN","GERENTE_GENERAL","GERENTE","AUDITOR_EMPRESA","AUDITOR","CONTADOR","RECURSOS_HUMANOS"})
    void companyWideRolesAndAliasesReceiveAllCompanyBranchesButNoOtherCompany(String role) {
        Actor admin=actor(role);
        UUID branch=UUID.randomUUID();
        jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,'Segunda sede')",branch,admin.company(),branch.toString());
        UUID notice=announcement(admin,"COMUNICADO","STAFF",0);
        jdbc.update("UPDATE gym_announcements SET draft_branch_id=? WHERE id=?",branch,notice);
        announcement(actor("ADMIN_EMPRESA"),"COMUNICADO","TODOS",0);
        assertEquals(1,inbox.unreadInboxCount(admin.email()));
        assertEquals(java.util.List.of(notice.toString()),inbox.inboxForAccount(admin.email(),false).stream().map(MemberWorkspaceService.MemberInboxItem::id).toList());
        inbox.markGeneralAnnouncementRead(admin.email(),notice.toString());
        assertEquals(0,inbox.unreadInboxCount(admin.email()));
    }
}
