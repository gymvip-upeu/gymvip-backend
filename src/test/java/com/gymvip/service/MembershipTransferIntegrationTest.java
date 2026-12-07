package com.gymvip.service;

import com.gymvip.dto.MembershipTransfer.*;
import com.gymvip.exception.ConflictException;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class MembershipTransferIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MembershipTransferService service;
    @Autowired MemberWorkspaceService workspace;
    UUID org,origin,destination,foreignBranch,account,client,membership,plan,period,manager;
    String email,managerEmail;
    @BeforeEach void fixture(){
        org=company();origin=branch(org);destination=branch(org);foreignBranch=branch(company());
        account=account("CLIENTE",org,origin);manager=account("ADMIN_EMPRESA",org,null);
        email=account+"@example.test";managerEmail=manager+"@example.test";
        client=UUID.randomUUID();plan=UUID.randomUUID();membership=UUID.randomUUID();period=UUID.randomUUID();UUID version=UUID.randomUUID();
        jdbc.update("INSERT INTO clients(id,first_name,last_name,birth_date,member_code,account_id,branch_id) VALUES (?,'Transfer','Fixture',DATE '1990-01-01',?,?,?)",client,"QA-"+client.toString().substring(0,20),account,origin);
        jdbc.update("INSERT INTO plans(id,name,duration_days,price_pen,organization_id,transfer_allowed) VALUES (?,?,30,100,?,true)",plan,plan.toString(),org);
        jdbc.update("INSERT INTO plan_versions(id,plan_id,version_number,name,duration_days,price_pen) VALUES (?,?,1,?,30,100)",version,plan,plan.toString());
        jdbc.update("INSERT INTO memberships(id,client_id,plan_version_id,start_date,end_date,status) VALUES (?,?,?,CURRENT_DATE-1,CURRENT_DATE+20,'VIGENTE')",membership,client,version);
        jdbc.update("INSERT INTO membership_periods(id,membership_id,plan_version_id,start_date,end_date) VALUES (?,?,?,CURRENT_DATE-1,CURRENT_DATE+20)",period,membership,version);
        jdbc.update("INSERT INTO payment_records(id,membership_id,period_id,amount_pen,currency,payment_method,payment_timestamp_utc) VALUES (?,?,?,100,'PEN','EFECTIVO',CURRENT_TIMESTAMP)",UUID.randomUUID(),membership,period);
    }
    Create request(){return new Create(UUID.randomUUID(),membership,destination,"Cambio solicitado");}
    @Test void approvedTransferPreservesPaidPeriodsAndUpdatesOnlyScopedMember(){
        var dates=jdbc.queryForMap("SELECT start_date,end_date FROM membership_periods WHERE id=?",period);
        var created=service.submit(email,request());
        assertEquals(origin,jdbc.queryForObject("SELECT branch_id FROM clients WHERE id=?",UUID.class,client));
        assertFalse(service.eligibility(email).eligible());
        var approved=service.decide(managerEmail,org,null,created.id(),new Decision("APROBADA","Ámbito y vigencia verificados"));
        assertEquals("APROBADA",approved.status());
        assertEquals(destination,jdbc.queryForObject("SELECT branch_id FROM clients WHERE id=?",UUID.class,client));
        assertEquals(destination,jdbc.queryForObject("SELECT primary_branch_id FROM accounts WHERE id=?",UUID.class,account));
        assertEquals(dates,jdbc.queryForMap("SELECT start_date,end_date FROM membership_periods WHERE id=?",period));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM membership_transfers WHERE client_id=?",Integer.class,client));
        assertTrue(jdbc.queryForObject("SELECT count(*) FROM notification_outbox WHERE idempotency_key LIKE ?",Integer.class,"transfer:"+created.id()+":%")>=2);
    }
    @Test void replayAndDecisionReplayDoNotDuplicateAuditOrNotices(){
        Create request=request();var created=service.submit(email,request);
        assertEquals(created.id(),service.submit(email,request).id());
        service.decide(managerEmail,org,null,created.id(),new Decision("RECHAZADA","No autorizado"));
        int notices=jdbc.queryForObject("SELECT count(*) FROM notification_outbox WHERE idempotency_key LIKE ?",Integer.class,"transfer:"+created.id()+":%");
        service.decide(managerEmail,org,null,created.id(),new Decision("RECHAZADA","No autorizado"));
        assertEquals(notices,jdbc.queryForObject("SELECT count(*) FROM notification_outbox WHERE idempotency_key LIKE ?",Integer.class,"transfer:"+created.id()+":%"));
        assertThrows(ConflictException.class,()->service.decide(managerEmail,org,null,created.id(),new Decision("APROBADA","Otro resultado")));
    }
    @Test void policyChangesAreRevalidated(){
        var created=service.submit(email,request());
        service.setPolicy(managerEmail,org,plan,new PolicyChange(false,0,"Suspender traslados"));
        assertThrows(ConflictException.class,()->service.decide(managerEmail,org,null,created.id(),new Decision("APROBADA","Verificado")));
        assertEquals("PENDIENTE",service.ownHistory(email).getFirst().status());
        assertEquals(origin,jdbc.queryForObject("SELECT branch_id FROM clients WHERE id=?",UUID.class,client));
    }
    @Test void expiredCancelledOrUnderpaidPeriodCannotAuthorizeTransfer(){
        jdbc.update("UPDATE payment_records SET amount_pen=1 WHERE period_id=?",period);
        assertFalse(service.eligibility(email).eligible());
        jdbc.update("UPDATE payment_records SET amount_pen=100 WHERE period_id=?",period);
        var created=service.submit(email,request());
        jdbc.update("UPDATE membership_periods SET cancelled_at_utc=CURRENT_TIMESTAMP WHERE id=?",period);
        assertThrows(ConflictException.class,()->service.decide(managerEmail,org,null,created.id(),new Decision("APROBADA","Verificado")));
        jdbc.update("UPDATE membership_periods SET cancelled_at_utc=NULL,start_date=CURRENT_DATE-30,end_date=CURRENT_DATE-1 WHERE id=?",period);
        assertThrows(ConflictException.class,()->service.decide(managerEmail,org,null,created.id(),new Decision("APROBADA","Verificado")));
        assertEquals(origin,jdbc.queryForObject("SELECT branch_id FROM clients WHERE id=?",UUID.class,client));
    }
    @Test void disabledDestinationIsRevalidatedBeforeApproval(){
        var created=service.submit(email,request());jdbc.update("UPDATE branches SET status='INACTIVO' WHERE id=?",destination);
        assertThrows(ConflictException.class,()->service.decide(managerEmail,org,null,created.id(),new Decision("APROBADA","Verificado")));
        assertEquals("PENDIENTE",service.ownHistory(email).getFirst().status());
    }
    @Test void promotedRequesterCannotMoveStaffScopeOrReceiveNewPlatformNotices(){
        var created=service.submit(email,request());
        jdbc.update("UPDATE account_roles SET role_id='SUPER_ADMIN' WHERE account_id=?",account);
        assertThrows(ConflictException.class,()->service.decide(managerEmail,org,null,created.id(),new Decision("APROBADA","Verificado")));
        assertEquals(origin,jdbc.queryForObject("SELECT primary_branch_id FROM accounts WHERE id=?",UUID.class,account));
        service.decide(managerEmail,org,null,created.id(),new Decision("RECHAZADA","La cuenta requiere revisión de ámbito"));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM notification_outbox WHERE recipient=? AND idempotency_key LIKE ?",Integer.class,account.toString(),"transfer:"+created.id()+":RECHAZADA:%"));
        assertTrue(workspace.inboxForAccount(email,false).stream().noneMatch(n->n.category().equals("TRASLADO_MEMBRESIA")));
    }
    @Test void stalePolicyRevisionCannotOverwriteNewerDecision(){
        var first=service.setPolicy(managerEmail,org,plan,new PolicyChange(false,0,"Suspender traslados"));
        assertEquals(1,first.revision());assertFalse(first.allowed());
        assertThrows(ConflictException.class,()->service.setPolicy(managerEmail,org,plan,new PolicyChange(true,0,"Intento con revisión anterior")));
        assertEquals(first,service.policy(managerEmail,org,plan));
    }
    @Test void localNoticesShareListCountReadArchiveAndCurrentScope(){
        service.submit(email,request());
        var own=workspace.inboxForAccount(email,false).stream().filter(n->n.category().equals("TRASLADO_MEMBRESIA")).toList();
        assertEquals(1,own.size());assertEquals(1,workspace.unreadInboxCount(email));
        workspace.markInboxRead(client,own.getFirst().id());assertEquals(0,workspace.unreadInboxCount(email));
        workspace.archiveInboxItem(email,own.getFirst().id());
        assertTrue(workspace.inboxForAccount(email,false).stream().noneMatch(n->n.id().equals(own.getFirst().id())));
        assertTrue(workspace.inboxForAccount(email,true).stream().anyMatch(n->n.id().equals(own.getFirst().id())));
        var notice=workspace.inboxForAccount(managerEmail,false).stream().filter(n->n.category().equals("TRASLADO_MEMBRESIA")).findFirst().orElseThrow();
        workspace.markGeneralAnnouncementRead(managerEmail,notice.id());assertEquals(0,workspace.unreadInboxCount(managerEmail));
        jdbc.update("UPDATE accounts SET organization_id=? WHERE id=?",company(),manager);
        assertTrue(workspace.inboxForAccount(managerEmail,false).stream().noneMatch(n->n.id().equals(notice.id())));
        assertThrows(Exception.class,()->workspace.markGeneralAnnouncementRead(managerEmail,notice.id()));
    }
    @Test void onlyOriginManagerCanDecideAndMixedRoleStaysWithinBranch(){
        var created=service.submit(email,request());UUID originManager=account("GERENTE_SEDE",org,origin),destinationManager=account("GERENTE_SEDE",org,destination);
        assertEquals(1,service.list(originManager+"@example.test",org,null).size());
        assertTrue(service.list(destinationManager+"@example.test",org,null).isEmpty());
        assertThrows(AccessDeniedException.class,()->service.decide(destinationManager+"@example.test",org,null,created.id(),new Decision("APROBADA","Verificado")));
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,'ADMIN_EMPRESA')",destinationManager);
        assertThrows(AccessDeniedException.class,()->service.decide(destinationManager+"@example.test",org,null,created.id(),new Decision("APROBADA","Verificado")));
        service.decide(originManager+"@example.test",org,null,created.id(),new Decision("APROBADA","Verificado"));
    }
    @Test void foreignCompanyAndForeignDestinationAreDenied(){
        assertThrows(ConflictException.class,()->service.submit(email,new Create(UUID.randomUUID(),membership,foreignBranch,"Cambio solicitado")));
        var created=service.submit(email,request());UUID stranger=account("ADMIN_EMPRESA",company(),null);
        assertThrows(AccessDeniedException.class,()->service.decide(stranger+"@example.test",org,null,created.id(),new Decision("APROBADA","Verificado")));
    }
    @Test void memberCanCancelPendingButOtherMemberCannotReadOrCancel(){
        var created=service.submit(email,request());UUID stranger=account("CLIENTE",org,origin);
        assertThrows(Exception.class,()->service.cancel(stranger+"@example.test",created.id()));
        assertEquals("CANCELADA",service.cancel(email,created.id()).status());
        assertTrue(service.eligibility(email).eligible());
    }
    @Test void platformRequiresExplicitCompanyAndIsNotOrdinaryNoticeRecipient(){
        UUID platform=account("SUPER_ADMIN",org,origin);
        assertThrows(IllegalArgumentException.class,()->service.list(platform+"@example.test",null,null));
        var created=service.submit(email,request());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM notification_outbox WHERE recipient=? AND idempotency_key LIKE ?",Integer.class,platform.toString(),"transfer:"+created.id()+":%"));
    }
    UUID company(){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,'Transfer company')",id,id.toString());return id;}
    UUID branch(UUID company){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,'Transfer branch')",id,company,id.toString());return id;}
    UUID account(String role,UUID company,UUID branch){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,status,must_change_password) VALUES (?,?,'unused-fixture',?,?,'ACTIVO',false)",id,id+"@example.test",company,branch);jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,role);return id;}
}
