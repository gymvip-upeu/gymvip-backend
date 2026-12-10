package com.gymvip.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.support.IsolatedPostgresTestConfiguration;
import com.gymvip.repository.SessionRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real loopback HTTP + BCrypt login + persisted session + JWT filter; no mock principals. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={
    "server.address=127.0.0.1", "cors.allowed-origins=http://127.0.0.1:5179", "spring.config.import=", "comms.push.enabled=false",
    "app.member-access.email-enabled=false", "app.seed.dev-defaults-enabled=false"
})
@Import({IsolatedPostgresTestConfiguration.class,AuthenticatedAcceptanceFixture.AcceptanceTime.class})
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
abstract class AuthenticatedAcceptanceFixture {
    @TestConfiguration(proxyBeanMethods=false)
    static class AcceptanceTime {
        @Bean @Primary Clock acceptanceClock() {
            return Clock.fixed(Instant.parse("2026-12-09T18:00:00Z"),ZoneOffset.UTC);
        }
    }
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired PasswordEncoder encoder;
    @Autowired TotpService totp;
    @Autowired Clock clock;
    @Autowired PlatformTransactionManager transactions;
    @Autowired SessionRepository sessions;
    static final String PASSWORD="Synthetic-QA-Only-29!";
    static final Set<String> MEMBERSHIP_READ=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO","ADMIN","GERENTE");
    static final Set<String> COMPANY_WIDE=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","ADMIN","GERENTE");
    final List<UUID> companies=new ArrayList<>(),branches=new ArrayList<>(),accounts=new ArrayList<>(),clients=new ArrayList<>(),plans=new ArrayList<>(),versions=new ArrayList<>(),memberships=new ArrayList<>(),periods=new ArrayList<>(),terminals=new ArrayList<>();
    final Set<String> auditEmails=new HashSet<>(),createdEmails=new HashSet<>();
    final Map<UUID,String> emails=new HashMap<>(),secrets=new HashMap<>();
    UUID company,foreign,branch,sibling,foreignBranch,payer,other,foreignMember;
    String passwordHash;
    final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    record Reply(int status,JsonNode body) { }
    @BeforeEach void fixture() {
        passwordHash=encoder.encode(PASSWORD);
        company=company();foreign=company();branch=branch(company);sibling=branch(company);foreignBranch=branch(foreign);
        payer=member(company,branch);other=member(company,sibling);foreignMember=member(foreign,foreignBranch);
        paid(payer,"INDIVIDUAL",1);paid(other,"INDIVIDUAL",1);paid(foreignMember,"INDIVIDUAL",1);
    }
    String scope(UUID member,UUID org,UUID site){return "/api/v1/memberships/clients/"+member+"/access?organizationId="+org+"&branchId="+site;}
    String login(UUID actor) throws Exception {
        Reply r=request("POST","/api/v1/auth/login",null,Map.of("email",emails.get(actor),"password",PASSWORD));
        assertEquals(200,r.status(),"Synthetic login must succeed without mocked authentication");
        if(r.body().path("mfaRequired").asBoolean()) {
            String code=totp.generateCodeForStep(secrets.get(actor),Instant.now().getEpochSecond()/30);
            r=request("POST","/api/v1/auth/mfa/verify-login",null,Map.of("challengeToken",r.body().path("challengeToken").asText(),"code",code));
            assertEquals(200,r.status(),"Synthetic MFA must complete");
        }
        String token=r.body().path("token").asText();assertEquals(3,token.split("\\.").length,"A signed JWT is required");return token;
    }
    Reply request(String method,String path,String token,Object payload) throws Exception {
        assertTrue(port>0 && port<65536);assertTrue(path.startsWith("/api/v1/"));
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(25)).header("Accept","application/json");
        if(token!=null)builder.header("Authorization","Bearer "+token);
        if(payload!=null)builder.header("Content-Type","application/json");
        builder.method(method,payload==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(),response.body().isBlank()?json.createObjectNode():json.readTree(response.body()));
    }
    UUID company(){UUID id=UUID.randomUUID();companies.add(id);jdbc.update("INSERT INTO organizations(id,code,name,is_published) VALUES (?,?,?,false)",id,"auth-qa-"+id,"Synthetic auth company");return id;}
    UUID branch(UUID org){UUID id=UUID.randomUUID();branches.add(id);jdbc.update("INSERT INTO branches(id,organization_id,code,name,status,is_published) VALUES (?,?,?,?,'ACTIVO',false)",id,org,"auth-qa-"+id,"Synthetic auth branch");return id;}
    UUID actor(String role,UUID org,UUID site){
        UUID id=UUID.randomUUID();accounts.add(id);String email=id+"@example.test";emails.put(id,email);auditEmails.add(email);
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,status,must_change_password,directory_only) VALUES (?,?,?,?,?,'ACTIVO',false,false)",id,email,passwordHash,org,site);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,role);
        if(role.equals("SUPER_ADMIN")){String secret=totp.generateSecret();secrets.put(id,secret);jdbc.update("UPDATE accounts SET mfa_enabled=true,totp_secret=? WHERE id=?",secret,id);}return id;
    }
    UUID member(UUID org,UUID site){UUID id=actor("CLIENTE",org,site);clients.add(id);jdbc.update("INSERT INTO clients(id,account_id,first_name,last_name,birth_date,member_code,branch_id,status) VALUES (?,?,'Synthetic','Authentication',DATE '1990-01-01',?,?,'ACTIVO')",id,id,"AU-"+id.toString().replace("-", "").substring(0,20),site);return id;}
    UUID paid(UUID client,String mode,int max){
        UUID plan=UUID.randomUUID(),version=UUID.randomUUID(),membership=UUID.randomUUID(),period=UUID.randomUUID();plans.add(plan);versions.add(version);memberships.add(membership);periods.add(period);
        UUID org=jdbc.queryForObject("SELECT b.organization_id FROM branches b JOIN clients c ON c.branch_id=b.id WHERE c.id=?",UUID.class,client);
        LocalDate today=LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));String name="Synthetic auth plan "+plan;
        jdbc.update("INSERT INTO plans(id,organization_id,name,duration_days,price_pen,access_mode,max_members) VALUES (?,?,?,30,100,?,?)",plan,org,name,mode,max);
        jdbc.update("INSERT INTO plan_versions(id,plan_id,version_number,name,duration_days,price_pen,access_mode,max_members) VALUES (?,?,1,?,30,100,?,?)",version,plan,name,mode,max);
        jdbc.update("INSERT INTO memberships(id,client_id,plan_version_id,start_date,end_date,status) VALUES (?,?,?,?,?,'VIGENTE')",membership,client,version,today,today.plusDays(30));
        jdbc.update("INSERT INTO membership_periods(id,membership_id,plan_version_id,start_date,end_date,created_at,policy_text) VALUES (?,?,?,?,?,?,'Synthetic authenticated acceptance')",period,membership,version,today,today.plusDays(30),LocalDateTime.now());
        jdbc.update("INSERT INTO payment_records(id,membership_id,period_id,amount_pen,currency,payment_method,registered_by_account_id,payment_timestamp_utc) VALUES (?,?,?,100,'PEN','EFECTIVO',?,?)",UUID.randomUUID(),membership,period,client,LocalDateTime.now());return period;
    }
    @AfterEach void removeOnlyOwnedFixture(){
        try { new TransactionTemplate(transactions).executeWithoutResult(tx->{
            // Resolve only pre-registered synthetic creation emails, even after a lost HTTP response.
            for(String email:createdEmails){
                auditEmails.add(email);
                for(UUID id:jdbc.query("SELECT id FROM accounts WHERE email=?",(r,n)->r.getObject(1,UUID.class),email))
                    if(!accounts.contains(id)){accounts.add(id);emails.put(id,email);}
            }
            for(String email:auditEmails)jdbc.update("DELETE FROM audit_events WHERE actor_email=?",email);
            for(UUID p:periods){jdbc.update("DELETE FROM membership_session_usage WHERE period_id=?",p);jdbc.update("DELETE FROM membership_family_members WHERE period_id=?",p);jdbc.update("DELETE FROM membership_corporate_beneficiaries WHERE period_id=?",p);}
            for(UUID c:clients){jdbc.update("DELETE FROM attendance_rejection_logs WHERE client_id=?",c);jdbc.update("DELETE FROM member_attendance WHERE client_id=?",c);jdbc.update("DELETE FROM student_verifications WHERE client_id=?",c);}
            for(UUID m:memberships)jdbc.update("DELETE FROM membership_corporate_contracts WHERE membership_id=?",m);
            for(UUID p:periods){jdbc.update("DELETE FROM payment_records WHERE period_id=?",p);jdbc.update("DELETE FROM membership_session_balances WHERE period_id=?",p);jdbc.update("DELETE FROM membership_periods WHERE id=?",p);}
            for(UUID m:memberships)jdbc.update("DELETE FROM memberships WHERE id=?",m);
            for(UUID v:versions)jdbc.update("DELETE FROM plan_versions WHERE id=?",v);
            for(UUID p:plans)jdbc.update("DELETE FROM plans WHERE id=?",p);
            for(UUID c:clients)jdbc.update("DELETE FROM clients WHERE id=?",c);
            for(UUID terminal:terminals){jdbc.update("DELETE FROM attendance_terminal_challenges WHERE terminal_id=?",terminal);jdbc.update("DELETE FROM attendance_terminals WHERE id=?",terminal);}
            for(UUID a:accounts){jdbc.update("DELETE FROM mfa_login_challenge_uses WHERE account_id=?",a);jdbc.update("DELETE FROM sessions WHERE account_id=?",a);jdbc.update("DELETE FROM account_roles WHERE account_id=?",a);jdbc.update("DELETE FROM accounts WHERE id=?",a);}
            for(UUID b:branches)jdbc.update("DELETE FROM branches WHERE id=?",b);
            for(UUID c:companies)jdbc.update("DELETE FROM organizations WHERE id=?",c);
        }); } finally { http.close(); }
    }
}
