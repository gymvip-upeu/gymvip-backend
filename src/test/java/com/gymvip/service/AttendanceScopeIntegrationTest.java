package com.gymvip.service;

import com.gymvip.features.attendance.application.AttendanceProcessingService;
import com.gymvip.security.TenantScopeResolver.OperationalScope;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class AttendanceScopeIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired AttendanceProcessingService service;
    @Autowired Clock clock;
    private UUID branch(UUID company) {
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,?) ON CONFLICT DO NOTHING",company,company.toString(),"Empresa QA");
        jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,?)",id,company,id.toString(),"Sede QA");
        return id;
    }
    private UUID client(UUID company,UUID branch,String name) {
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id) VALUES (?,?,?,?,?)",
            id,id+"@example.test","unused",company,branch);
        jdbc.update("INSERT INTO clients(id,first_name,last_name,birth_date,member_code,account_id,branch_id) VALUES (?,?,?,DATE '1990-01-01',?,?,?)",
            id,name,"Prueba","QA-"+id.toString().substring(0,8),id,branch);
        return id;
    }
    private void attendance(UUID client,LocalDate day) {
        jdbc.update("INSERT INTO member_attendance(id,client_id,attendance_date,checked_at_utc,recorded_by) VALUES (?,?,?,?,'qa')",
            UUID.randomUUID(),client,day,java.sql.Timestamp.from(day.atTime(16,0).toInstant(ZoneOffset.UTC)));
    }
    @Test void companyBranchFiltersAlsoApplyToFeedStatisticsAndCsv() {
        UUID company=UUID.randomUUID(),other=UUID.randomUUID();
        UUID a=branch(company),b=branch(company),foreign=branch(other);
        UUID clientA=client(company,a,"Visible"),clientB=client(company,b,"OtraSede"),clientForeign=client(other,foreign,"Ajeno");
        LocalDate today=LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));
        attendance(clientA,today);attendance(clientB,today);attendance(clientForeign,today);
        jdbc.update("INSERT INTO attendance_rejection_logs(id,client_id,attendance_date,attempted_at_utc,rejection_reason) VALUES (?,?,?,?,?)",
            UUID.randomUUID(),clientA,today,java.sql.Timestamp.from(clock.instant()),"COVERAGE_EXPIRED");
        var selected=new OperationalScope(company,a);
        var page=service.queryAttendanceAgenda(today,today,null,"TODOS","TODOS",0,20,selected);
        assertEquals(2,page.totalElements());assertEquals(2,page.content().size());
        assertEquals(1,page.stats().totalIngresosHoy());assertEquals(1,page.stats().totalRechazosHoy());
        assertEquals(1,service.getRecentFeed(50,selected,null).size());
        var filtered=service.queryAttendanceAgenda(today,today,"Visible","MANUAL","APROBADO",0,20,selected);
        assertEquals(1,filtered.totalElements());assertEquals(1,filtered.content().size());
        String csv=service.exportAttendanceCsv(today,today,null,"TODOS","TODOS",selected);
        assertTrue(csv.contains("Hora_Lima"));assertTrue(csv.contains("11:00"));
        assertFalse(csv.contains("OtraSede"));assertFalse(csv.contains("Ajeno"));
        assertEquals(3,csv.lines().count());
    }
    @Test void exportIncludesAllPagesAndPreservesTheSameQueryFilter() {
        UUID company=UUID.randomUUID(),branch=branch(company),client=client(company,branch,"ListadoCompleto");
        LocalDate start=LocalDate.of(2026,1,1);
        for(int day=0;day<105;day++) attendance(client,start.plusDays(day));
        var selected=new OperationalScope(company,branch);
        assertEquals(105,service.queryAttendanceAgenda(start,start.plusDays(104),"ListadoCompleto","MANUAL","APROBADO",0,20,selected).totalElements());
        String csv=service.exportAttendanceCsv(start,start.plusDays(104),"ListadoCompleto","MANUAL","APROBADO",selected);
        assertEquals(106,csv.lines().count());
    }
    private String challenge(UUID branch) {
        UUID terminal=UUID.randomUUID();
        String token=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO attendance_terminals(id,name,venue_id,status,created_by,created_at_utc,shared_secret) VALUES (?,?,?,'ACTIVA','qa',?,?)",
            terminal,"Terminal privada",branch,java.sql.Timestamp.from(clock.instant()),UUID.randomUUID().toString());
        jdbc.update("INSERT INTO attendance_terminal_challenges(id,terminal_id,challenge_token,issued_at_utc,expires_at_utc,created_by) VALUES (?,?,?,?,?,'qa')",
            UUID.randomUUID(),terminal,token,java.sql.Timestamp.from(clock.instant()),java.sql.Timestamp.from(clock.instant().plusSeconds(60)));
        return token;
    }

    @Test void memberCannotUseQrFromAnotherBranchOrCompany() {
        UUID company=UUID.randomUUID(),own=branch(company),sibling=branch(company),foreign=branch(UUID.randomUUID());
        UUID member=client(company,own,"Socio QR");
        for(UUID target:List.of(sibling,foreign)) {
            var response=service.processMemberSelfCheckIn(member+"@example.test",challenge(target),UUID.randomUUID(),"127.0.0.1");
            assertEquals("TERMINAL_SCOPE_DENIED",response.status());
            assertFalse(response.recorded());
            assertFalse(response.message().contains("Terminal privada"));
        }
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM member_attendance WHERE client_id=?",Integer.class,member));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM attendance_rejection_logs WHERE client_id=? AND terminal_id IS NULL AND rejection_reason='TERMINAL_SCOPE_DENIED'",Integer.class,member));
        // Own-branch QR passes scope validation and still requires a paid membership.
        assertEquals("MEMBERSHIP_NOT_STARTED",service.processMemberSelfCheckIn(
            member+"@example.test",challenge(own),UUID.randomUUID(),"127.0.0.1").status());
    }

    @Test void legacyTerminalIsOnlyUsableInTheOriginalBranch() {
        UUID company=UUID.randomUUID(),own=branch(company),member=client(company,own,"Socio moderno");
        var response=service.processMemberSelfCheckIn(member+"@example.test",challenge(null),UUID.randomUUID(),"127.0.0.1");
        assertEquals("TERMINAL_SCOPE_DENIED",response.status());
        assertFalse(response.recorded());
    }

    @Test void inconsistentAccountCompanyCannotAuthorizeAValidBranchQr() {
        UUID company=UUID.randomUUID(),own=branch(company),other=UUID.randomUUID();
        UUID member=client(company,own,"Ficha inconsistente");
        branch(other);
        jdbc.update("UPDATE accounts SET organization_id=? WHERE id=?",other,member);
        assertEquals("TERMINAL_SCOPE_DENIED",service.processMemberSelfCheckIn(
            member+"@example.test",challenge(own),UUID.randomUUID(),"127.0.0.1").status());
    }

    @Test void legacyTerminalStillReachesMembershipValidationForOriginalBranch() {
        UUID company=com.gymvip.security.TenantScopeResolver.DEFAULT_ORG_ID;
        UUID own=com.gymvip.security.TenantScopeResolver.DEFAULT_BRANCH_ID;
        UUID member=client(company,own,"Socio legado");
        jdbc.update("UPDATE clients SET branch_id=NULL WHERE id=?",member);
        jdbc.update("UPDATE accounts SET primary_branch_id=NULL WHERE id=?",member);
        assertEquals("MEMBERSHIP_NOT_STARTED",service.processMemberSelfCheckIn(
            member+"@example.test",challenge(null),UUID.randomUUID(),"127.0.0.1").status());
    }

}
