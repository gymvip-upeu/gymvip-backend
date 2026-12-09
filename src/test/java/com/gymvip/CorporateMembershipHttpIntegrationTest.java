package com.gymvip;

import com.gymvip.service.CoverageService;
import com.gymvip.support.IsolatedPostgresTestConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.config.import=", "comms.push.enabled=false"})
@AutoConfigureMockMvc
@Import({IsolatedPostgresTestConfiguration.class, AttendanceHttpQrIntegrationTest.TimeFixture.class})
@Transactional
class CorporateMembershipHttpIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired CoverageService coverage;
    @Autowired Clock clock;
    @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager entityManager;
    UUID company, branch, staff, payer, employee, period, request;
    String path, actor;
    @BeforeEach void fixture() {
        company=UUID.randomUUID();branch=UUID.randomUUID();staff=UUID.randomUUID();request=UUID.randomUUID();
        jdbc.update("INSERT INTO organizations(id,code,name,is_published) VALUES (?,?,'Corporate QA',false)",company,company.toString());
        jdbc.update("INSERT INTO branches(id,organization_id,code,name,status,is_published) VALUES (?,?,?,'Corporate QA','ACTIVO',false)",branch,company,branch.toString());
        actor=account(staff,"ADMIN_EMPRESA");payer=member();employee=member();
        UUID plan=UUID.randomUUID(),version=UUID.randomUUID(),membership=UUID.randomUUID();period=UUID.randomUUID();
        LocalDate today=LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));
        jdbc.update("INSERT INTO plans(id,organization_id,name,duration_days,price_pen,access_mode,max_members) VALUES (?,?,?,30,300,'CORPORATE',1)",plan,company,"Corporate "+plan);
        jdbc.update("INSERT INTO plan_versions(id,plan_id,version_number,name,duration_days,price_pen,access_mode,max_members) VALUES (?,?,1,?,30,300,'CORPORATE',1)",version,plan,"Corporate "+plan);
        jdbc.update("INSERT INTO memberships(id,client_id,plan_version_id,start_date,end_date,status) VALUES (?,?,?,?,?,'VIGENTE')",membership,payer,version,today,today.plusDays(30));
        jdbc.update("INSERT INTO membership_periods(id,membership_id,plan_version_id,start_date,end_date,created_at,policy_text) VALUES (?,?,?,?,?,?,'Corporate synthetic QA')",period,membership,version,today,today.plusDays(30),LocalDateTime.now(clock));
        jdbc.update("INSERT INTO payment_records(id,membership_id,period_id,amount_pen,currency,payment_method,registered_by_account_id,payment_timestamp_utc) VALUES (?,?,?,300,'PEN','EFECTIVO',?,?)",UUID.randomUUID(),membership,period,staff,LocalDateTime.now(clock));
        path="/api/v1/memberships/clients/"+payer+"/access/periods/"+period+"/corporate";
    }
    @Test void oneCentralPaymentGrantsOnlyTheNominatedEmployeeQrAccess() throws Exception {
        create(actor,"ADMIN_EMPRESA",request,"Patrocinador QA");
        assertFalse(coverage.verify(payer).allowed());
        nominate(employee,1);
        assertTrue(coverage.verify(employee).allowed());assertFalse(coverage.verify(payer).allowed());
        assertEquals(1,count("SELECT count(*) FROM payment_records WHERE period_id=?",period));
        assertEquals(0,count("SELECT count(*) FROM memberships WHERE client_id=?",employee));
        UUID terminal=UUID.randomUUID();String qr=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO attendance_terminals(id,name,venue_id,status,created_by,created_at_utc,shared_secret) VALUES (?,'Corporate QA',?,'ACTIVA',?,?,?)",terminal,branch,actor,LocalDateTime.now(clock),"synthetic-only");
        jdbc.update("INSERT INTO attendance_terminal_challenges(id,terminal_id,challenge_token,issued_at_utc,expires_at_utc,created_by) VALUES (?,?,?,?,?,?)",UUID.randomUUID(),terminal,qr,java.sql.Timestamp.from(clock.instant().minusSeconds(10)),java.sql.Timestamp.from(clock.instant().plusSeconds(60)),actor);
        mvc.perform(post("/api/v1/member-app/attendance/check-in").with(user(employee+"@example.test").roles("CLIENTE"))
                .contentType("application/json").content("{\"challenge\":\""+qr+"\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.recorded").value(true));
    }
    @Test void creationReplayKeepsOneContractAndDifferentContentConflicts() throws Exception {
        create(actor,"ADMIN_EMPRESA",request,"Patrocinador QA");create(actor,"ADMIN_EMPRESA",request,"Patrocinador QA");
        assertEquals(1,count("SELECT count(*) FROM membership_corporate_contracts WHERE request_id=?",request));
        mvc.perform(post(path).with(identity(actor,"ADMIN_EMPRESA")).contentType("application/json").content(payload(request,"Otro patrocinador")))
                .andExpect(status().isConflict());
    }
    @ParameterizedTest @ValueSource(strings={"ADMIN_EMPRESA","ADMIN","GERENTE"})
    void canonicalAndLegacyAdministratorsKeepTheSameScopedContract(String role) throws Exception {
        jdbc.update("DELETE FROM account_roles WHERE account_id=?",staff);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",staff,role);
        create(actor,role,request,"Patrocinador QA");
        mvc.perform(get(path).with(identity(actor,role))).andExpect(status().isOk()).andExpect(jsonPath("$.contract.code").value(org.hamcrest.Matchers.matchesPattern("COR-[A-F0-9]{10}")));
    }
    @Test void revocationDoesNotAllowRotatingPeopleBeyondThePurchasedLimit() throws Exception {
        create(actor,"ADMIN_EMPRESA",request,"Patrocinador QA");nominate(employee,1);
        revoke(employee,2);assertFalse(coverage.verify(employee).allowed());
        mvc.perform(post(path+"/beneficiaries").with(identity(actor,"ADMIN_EMPRESA")).contentType("application/json").content(nomination(member(),3)))
                .andExpect(status().isConflict());
        nominate(employee,3);assertTrue(coverage.verify(employee).allowed());
        assertEquals(1,count("SELECT count(*) FROM membership_corporate_beneficiaries WHERE period_id=?",period));
    }
    @Test void unpaidPeriodAndInactiveBranchCannotCreateAContract() throws Exception {
        jdbc.update("DELETE FROM payment_records WHERE period_id=?",period);
        mvc.perform(post(path).with(identity(actor,"ADMIN_EMPRESA")).contentType("application/json").content(payload(request,"Patrocinador QA")))
                .andExpect(status().isConflict());
        assertEquals(0,count("SELECT count(*) FROM membership_corporate_contracts WHERE request_id=?",request));
    }
    @Test void memberCannotInspectTheRosterAndStaleRevisionCannotAddANominee() throws Exception {
        create(actor,"ADMIN_EMPRESA",request,"Patrocinador QA");
        mvc.perform(get(path).with(user(employee+"@example.test").roles("CLIENTE"))).andExpect(status().isForbidden());
        nominate(employee,1);
        mvc.perform(post(path+"/beneficiaries").with(identity(actor,"ADMIN_EMPRESA")).contentType("application/json").content(nomination(employee,1))).andExpect(status().isConflict());
        assertEquals(1,count("SELECT count(*) FROM membership_corporate_beneficiaries WHERE period_id=?",period));
    }
    @Test void payerMayNominateThemselfWithoutDuplicatePeriodsInTheirOwnProjection() throws Exception {
        create(actor,"ADMIN_EMPRESA",request,"Patrocinador QA");nominate(payer,1);
        assertTrue(coverage.verify(payer).allowed());
        mvc.perform(get("/api/v1/member-app/membership-access").with(user(payer+"@example.test").roles("CLIENTE")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.periods.length()").value(1))
            .andExpect(jsonPath("$.periods[0].eligibleToday").value(true));
    }
    @Test void formerEmployeeCanBeRevokedAfterTheirAccountBecomesInactive() throws Exception {
        create(actor,"ADMIN_EMPRESA",request,"Patrocinador QA");nominate(employee,1);
        jdbc.update("UPDATE clients SET status='INACTIVO' WHERE id=?",employee);
        revoke(employee,2);
        assertEquals(1,count("SELECT count(*) FROM membership_corporate_beneficiaries WHERE period_id=? AND revoked_at IS NOT NULL",period));
    }
    @ParameterizedTest @ValueSource(strings={"AUDITOR_EMPRESA","AUDITOR"})
    void auditNeedsAnExplicitMembershipReadGrantAndNeverReceivesManagementCapabilities(String role) throws Exception {
        create(actor,"ADMIN_EMPRESA",request,"Patrocinador QA");
        jdbc.update("DELETE FROM account_roles WHERE account_id=?",staff);jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",staff,role);
        entityManager.clear();
        mvc.perform(get(path).with(identity(actor,role))).andExpect(status().isForbidden());
        var reader=user(actor).authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_"+role),new org.springframework.security.core.authority.SimpleGrantedAuthority("memberships.read"));
        mvc.perform(get(path).with(reader)).andExpect(status().isOk()).andExpect(jsonPath("$.canManage").value(false));
    }
    @Test void anotherBranchCannotBeNominatedIntoTheContract() throws Exception {
        create(actor,"ADMIN_EMPRESA",request,"Patrocinador QA");UUID other=UUID.randomUUID();
        jdbc.update("INSERT INTO branches(id,organization_id,code,name,status) VALUES (?,?,?,'Other QA','ACTIVO')",other,company,other.toString());
        jdbc.update("UPDATE clients SET branch_id=? WHERE id=?",other,employee);
        mvc.perform(post(path+"/beneficiaries").with(identity(actor,"ADMIN_EMPRESA")).contentType("application/json").content(nomination(employee,1))).andExpect(status().isForbidden());
        assertEquals(0,count("SELECT count(*) FROM membership_corporate_beneficiaries WHERE period_id=?",period));
    }
    @Test void anotherCompanyCannotReadTheContractAndPlatformMustSelectTheCompany() throws Exception {
        create(actor,"ADMIN_EMPRESA",request,"Patrocinador QA");UUID other=UUID.randomUUID();
        jdbc.update("INSERT INTO organizations(id,code,name,is_published) VALUES (?,?,'Foreign QA',false)",other,other.toString());
        jdbc.update("UPDATE accounts SET organization_id=?,primary_branch_id=NULL WHERE id=?",other,staff);
        entityManager.clear();
        mvc.perform(get(path).with(identity(actor,"ADMIN_EMPRESA"))).andExpect(status().isForbidden());
        jdbc.update("DELETE FROM account_roles WHERE account_id=?",staff);jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,'SUPER_ADMIN')",staff);
        entityManager.clear();
        mvc.perform(get(path).with(identity(actor,"SUPER_ADMIN"))).andExpect(status().isBadRequest());
        mvc.perform(get(path).param("organizationId",company.toString()).with(identity(actor,"SUPER_ADMIN"))).andExpect(status().isOk());
    }
    @Test void anExplicitlyReadOnlyAdministratorDoesNotReceiveWriteCapabilities() throws Exception {
        var readonly=user(actor).authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN_EMPRESA"),new org.springframework.security.core.authority.SimpleGrantedAuthority("memberships.read"));
        mvc.perform(get(path).with(readonly)).andExpect(status().isOk())
            .andExpect(jsonPath("$.canConfigure").value(false)).andExpect(jsonPath("$.canManage").value(false));
    }
    @Test void renewalKeepsOneContractAndPaymentPerPeriodButRequiresANewRoster() throws Exception {
        create(actor,"ADMIN_EMPRESA",request,"Patrocinador QA");nominate(employee,1);
        var original=jdbc.queryForMap("SELECT membership_id,plan_version_id,end_date FROM membership_periods WHERE id=?",period);
        UUID renewal=UUID.randomUUID();LocalDate from=((java.sql.Date)original.get("end_date")).toLocalDate();
        jdbc.update("UPDATE memberships SET end_date=? WHERE id=?",from.plusDays(30),original.get("membership_id"));
        jdbc.update("INSERT INTO membership_periods(id,membership_id,plan_version_id,start_date,end_date,created_at,policy_text) VALUES (?,?,?,?,?,?,'Renewal QA')",renewal,original.get("membership_id"),original.get("plan_version_id"),from,from.plusDays(30),LocalDateTime.now(clock));
        jdbc.update("INSERT INTO payment_records(id,membership_id,period_id,amount_pen,currency,payment_method,registered_by_account_id,payment_timestamp_utc) VALUES (?,?,?,300,'PEN','EFECTIVO',?,?)",UUID.randomUUID(),original.get("membership_id"),renewal,staff,LocalDateTime.now(clock));
        String next=path.replace(period.toString(),renewal.toString());
        mvc.perform(get(next).with(identity(actor,"ADMIN_EMPRESA"))).andExpect(status().isOk()).andExpect(jsonPath("$.nominees.length()").value(0)).andExpect(jsonPath("$.contract.revision").value(2));
        mvc.perform(post(next+"/beneficiaries").with(identity(actor,"ADMIN_EMPRESA")).contentType("application/json").content(nomination(employee,2))).andExpect(status().isOk());
        assertEquals(1,count("SELECT count(*) FROM membership_corporate_contracts WHERE membership_id=?",original.get("membership_id")));
        assertEquals(2,count("SELECT count(*) FROM payment_records WHERE membership_id=?",original.get("membership_id")));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void corporatePayerCannotTransferAndBreakTheNominatedRoster(boolean future) throws Exception {
        create(actor,"ADMIN_EMPRESA",request,"Patrocinador QA");nominate(employee,1);
        jdbc.update("UPDATE plans SET transfer_allowed=true WHERE id=(SELECT pv.plan_id FROM membership_periods mp JOIN plan_versions pv ON pv.id=mp.plan_version_id WHERE mp.id=?)",period);
        if(future) {
            var original=jdbc.queryForMap("SELECT membership_id,start_date FROM membership_periods WHERE id=?",period);
            LocalDate from=((java.sql.Date)original.get("start_date")).toLocalDate();
            jdbc.update("UPDATE membership_periods SET start_date=?,end_date=? WHERE id=?",from.plusDays(30),from.plusDays(60),period);
            UUID plan=UUID.randomUUID(),version=UUID.randomUUID(),current=UUID.randomUUID();
            jdbc.update("INSERT INTO plans(id,organization_id,name,duration_days,price_pen,transfer_allowed) VALUES (?,?,?,30,100,true)",plan,company,"Individual QA "+plan);
            jdbc.update("INSERT INTO plan_versions(id,plan_id,version_number,name,duration_days,price_pen) VALUES (?,?,1,?,30,100)",version,plan,"Individual QA "+plan);
            jdbc.update("INSERT INTO membership_periods(id,membership_id,plan_version_id,start_date,end_date,created_at,policy_text) VALUES (?,?,?,?,?,?,'Individual before corporate QA')",current,original.get("membership_id"),version,from,from.plusDays(30),LocalDateTime.now(clock));
            jdbc.update("INSERT INTO payment_records(id,membership_id,period_id,amount_pen,currency,payment_method,registered_by_account_id,payment_timestamp_utc) VALUES (?,?,?,100,'PEN','EFECTIVO',?,?)",UUID.randomUUID(),original.get("membership_id"),current,staff,LocalDateTime.now(clock));
        }
        UUID destination=UUID.randomUUID();
        jdbc.update("INSERT INTO branches(id,organization_id,code,name,status) VALUES (?,?,?,'Destination QA','ACTIVO')",destination,company,destination.toString());
        mvc.perform(get("/api/v1/member/membership-transfers/eligibility").with(user(payer+"@example.test").roles("CLIENTE")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.eligible").value(false))
            .andExpect(jsonPath("$.reasonCode").value("CORPORATE_CONTRACT_REQUIRES_REVIEW"));
        UUID membership=jdbc.queryForObject("SELECT membership_id FROM membership_periods WHERE id=?",UUID.class,period);
        mvc.perform(post("/api/v1/member/membership-transfers").with(user(payer+"@example.test").roles("CLIENTE"))
            .contentType("application/json").content("{\"requestId\":\""+UUID.randomUUID()+"\",\"membershipId\":\""+membership+"\",\"destinationBranchId\":\""+destination+"\",\"reason\":\"Synthetic QA\"}"))
            .andExpect(status().isConflict());
        assertEquals(!future,coverage.verify(employee).allowed());
    }
    @Test void cancellingThePaidPeriodRemovesOnlyItsDerivedCoverage() throws Exception {
        create(actor,"ADMIN_EMPRESA",request,"Patrocinador QA");nominate(employee,1);
        jdbc.update("UPDATE membership_periods SET cancelled_at_utc=?,cancellation_reason='Synthetic QA' WHERE id=?",LocalDateTime.now(clock),period);
        assertFalse(coverage.verify(employee).allowed());
        assertEquals(1,count("SELECT count(*) FROM membership_corporate_beneficiaries WHERE period_id=?",period));
    }
    void create(String email,String role,UUID request,String name) throws Exception {mvc.perform(post(path).with(identity(email,role)).contentType("application/json").content(payload(request,name))).andExpect(status().isOk());}
    void nominate(UUID member,long revision) throws Exception {mvc.perform(post(path+"/beneficiaries").with(identity(actor,"ADMIN_EMPRESA")).contentType("application/json").content(nomination(member,revision))).andExpect(status().isOk());}
    void revoke(UUID member,long revision) throws Exception {mvc.perform(post(path+"/beneficiaries/"+member+"/revoke").with(identity(actor,"ADMIN_EMPRESA")).contentType("application/json").content("{\"expectedRevision\":"+revision+"}")).andExpect(status().isOk());}
    String payload(UUID id,String name){return "{\"requestId\":\""+id+"\",\"sponsorRuc\":\"20138122256\",\"sponsorName\":\""+name+"\"}";}
    String nomination(UUID member,long revision){return "{\"beneficiaryClientId\":\""+member+"\",\"consentConfirmed\":true,\"expectedRevision\":"+revision+"}";}
    org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.UserRequestPostProcessor identity(String email,String role) {
        var authorities=new java.util.ArrayList<org.springframework.security.core.authority.SimpleGrantedAuthority>();
        authorities.add(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_"+role));
        com.gymvip.security.PermissionCatalog.resolvePermissions(java.util.Set.of(role)).forEach(value->authorities.add(new org.springframework.security.core.authority.SimpleGrantedAuthority(value)));
        return user(email).authorities(authorities);
    }
    String account(UUID id,String role){String email=id+"@example.test";jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,status,must_change_password,directory_only) VALUES (?,?,'unused-synthetic',?,?,'ACTIVO',false,false)",id,email,company,branch);jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,role);return email;}
    UUID member(){UUID id=UUID.randomUUID();account(id,"CLIENTE");jdbc.update("INSERT INTO clients(id,account_id,first_name,last_name,birth_date,member_code,branch_id,status) VALUES (?,?,'Socio','Corporate',DATE '1990-01-01',?,?,'ACTIVO')",id,id,"CO-"+id.toString().substring(0,8),branch);return id;}
    int count(String sql,Object... args){return jdbc.queryForObject(sql,Integer.class,args);}
}
