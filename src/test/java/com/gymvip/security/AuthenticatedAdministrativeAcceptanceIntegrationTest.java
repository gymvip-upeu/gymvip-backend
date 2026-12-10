package com.gymvip.security;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Administrative commands use the REST API, not SQL edits of roles or sessions. */
class AuthenticatedAdministrativeAcceptanceIntegrationTest extends AuthenticatedAcceptanceFixture {
    @ParameterizedTest @ValueSource(strings={"ADMIN_EMPRESA","ADMIN","GERENTE_GENERAL","GERENTE"})
    void ordinaryRoleChangeRevokesTheOldJwtAndLeavesAnAuthorizedAudit(String role) throws Exception {
        UUID operator=actor(role,company,branch),worker=actor("RECEPCION",company,branch);
        String admin=login(operator),previous=login(worker);
        assertEquals(200,request("PATCH",account(worker)+"/role",admin,Map.of("role","ENTRENADOR")).status());
        assertEquals(401,request("GET","/api/v1/auth/me",previous,null).status());
        String current=login(worker);
        Reply me=request("GET","/api/v1/auth/me",current,null);assertEquals(200,me.status());
        assertTrue(contains(me.body().path("roles"),"ENTRENADOR"));
        assertEquals(403,request("GET",scope(payer,company,branch),current,null).status());
        assertAudit(admin,worker,"UPDATE_STAFF_ROLE");
    }
    @ParameterizedTest @ValueSource(strings={"ADMIN_EMPRESA","GERENTE_SEDE"})
    void companyAndBranchRestrictionsApplyToEveryAdministrativeCommand(String role) throws Exception {
        UUID operator=actor(role,company,branch);
        UUID target=role.equals("ADMIN_EMPRESA")?actor("RECEPCION",foreign,foreignBranch):actor("RECEPCION",company,sibling);
        String admin=login(operator),previous=login(target);
        UUID deniedCompany=role.equals("ADMIN_EMPRESA")?foreign:company;
        UUID deniedBranch=role.equals("ADMIN_EMPRESA")?foreignBranch:sibling;
        assertEquals(403,request("GET","/api/v1/accounts?organizationId="+deniedCompany+"&branchId="+deniedBranch,admin,null).status());
        assertEquals(403,request("PATCH",account(target)+"/role",admin,Map.of("role","ENTRENADOR")).status());
        assertEquals(403,request("PATCH",account(target),admin,profile(emails.get(target),"Rejected change")).status());
        assertEquals(403,request("POST",account(target)+"/revoke-sessions",admin,Map.of()).status());
        assertEquals(200,request("GET","/api/v1/auth/me",previous,null).status());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE actor_email=? AND entity_id=?",Integer.class,emails.get(operator),target.toString()));
    }
    @Test void ordinaryDelegationCannotElevatePrivilegesOrChangeItsOwnRole() throws Exception {
        UUID operator=actor("ADMIN_EMPRESA",company,branch),worker=actor("RECEPCION",company,branch);
        String admin=login(operator),previous=login(worker);
        assertEquals(403,request("PATCH",account(worker)+"/role",admin,Map.of("role","ADMIN_EMPRESA")).status());
        assertEquals(403,request("PATCH",account(operator)+"/role",admin,Map.of("role","ENTRENADOR")).status());
        assertEquals(200,request("GET","/api/v1/auth/me",previous,null).status());
    }
    @Test void privilegedMigrationRequiresFreshPasswordAndTotpAndRevokesBothOldRoles() throws Exception {
        UUID root=actor("SUPER_ADMIN",company,branch),worker=actor("RECEPCION",company,branch);
        actor("ADMIN_EMPRESA",company,branch); // Retain another company administrator during revocation.
        String platform=login(root),previous=login(worker);
        var payload=new HashMap<String,Object>();payload.put("accountId",worker);payload.put("targetRole","ADMIN_EMPRESA");
        payload.put("currentPassword","Wrong synthetic password");payload.put("reason","Synthetic controlled privilege review");payload.put("mfaCode",code(root));
        String path="/api/v1/security/privileged/migrate-admin-role";
        assertEquals(401,request("POST",path,platform,payload).status());
        String valid=code(root);payload.put("currentPassword",PASSWORD);payload.put("mfaCode",(valid.charAt(0)=='9'?"0":"9")+valid.substring(1));
        assertEquals(401,request("POST",path,platform,payload).status());
        assertEquals(200,request("GET","/api/v1/auth/me",previous,null).status());
        payload.put("mfaCode",code(root));assertEquals(200,request("POST",path,platform,payload).status());
        assertEquals(401,request("GET","/api/v1/auth/me",previous,null).status());
        String elevated=login(worker);
        assertTrue(contains(request("GET","/api/v1/auth/me",elevated,null).body().path("roles"),"ADMIN_EMPRESA"));
        var revoke=Map.of("accountId",worker,"replacementRole","RECEPCION","currentPassword",PASSWORD,"mfaCode",code(root),"reason","Synthetic controlled privilege withdrawal");
        assertEquals(200,request("POST","/api/v1/security/privileged/revoke-role",platform,revoke).status());
        assertEquals(401,request("GET","/api/v1/auth/me",elevated,null).status());
        assertAudit(platform,worker,"CHANGE_PRIVILEGED_ROLE");
    }
    @Test void profileEmailChangeRevokesThePreviousSessionAndPreservesThePassword() throws Exception {
        UUID operator=actor("ADMIN_EMPRESA",company,branch),worker=actor("RECEPCION",company,branch);
        String admin=login(operator),previous=login(worker);
        String replacement=UUID.randomUUID()+"@example.test";auditEmails.add(replacement);
        assertEquals(200,request("PATCH",account(worker),admin,profile(replacement,"Updated synthetic staff")).status());
        assertEquals(401,request("GET","/api/v1/auth/me",previous,null).status());
        emails.put(worker,replacement);assertNotNull(login(worker));
        assertAudit(admin,worker,"UPDATE_STAFF_PROFILE");
    }
    @Test void explicitRevocationAndInactivationInvalidateSessionsButNotTheOperator() throws Exception {
        UUID operator=actor("ADMIN_EMPRESA",company,branch),worker=actor("RECEPCION",company,branch);
        String admin=login(operator),previous=login(worker);
        assertEquals(204,request("POST",account(worker)+"/revoke-sessions",admin,Map.of()).status());
        assertEquals(401,request("GET","/api/v1/auth/me",previous,null).status());
        previous=login(worker);
        assertEquals(200,request("PATCH",account(worker)+"/status",admin,Map.of("status","INACTIVO")).status());
        assertEquals(401,request("GET","/api/v1/auth/me",previous,null).status());
        assertEquals(401,request("POST","/api/v1/auth/login",null,Map.of("email",emails.get(worker),"password",PASSWORD)).status());
        assertEquals(200,request("PATCH",account(worker)+"/status",admin,Map.of("status","ACTIVO")).status());
        assertNotNull(login(worker));assertEquals(200,request("GET","/api/v1/auth/me",admin,null).status());
        assertAudit(admin,worker,"REVOKE_SESSIONS");
    }
    @Test void createStaffKeepsExplicitCompanyBranchAndRejectsDuplicateEmail() throws Exception {
        String admin=login(actor("ADMIN_EMPRESA",company,branch));String email=UUID.randomUUID()+"@example.test";
        var body=Map.of("email",email,"password",PASSWORD,"role","RECEPCION","firstName","Synthetic","lastName","Created","organizationId",company,"branchId",branch);
        createdEmails.add(email);
        Reply result=request("POST","/api/v1/accounts",admin,body);
        // Register by our unique synthetic email before assertions, also if the response was lost.
        for(UUID id:jdbc.query("SELECT id FROM accounts WHERE email=?",(r,n)->r.getObject(1,UUID.class),email)){
            accounts.add(id);emails.put(id,email);auditEmails.add(email);
        }
        assertEquals(201,result.status());UUID created=UUID.fromString(result.body().path("id").asText());
        assertEquals(company,jdbc.queryForObject("SELECT organization_id FROM accounts WHERE id=?",UUID.class,created));
        assertEquals(branch,jdbc.queryForObject("SELECT primary_branch_id FROM accounts WHERE id=?",UUID.class,created));
        assertEquals(409,request("POST","/api/v1/accounts",admin,body).status());
        assertAudit(admin,created,"CREATE_STAFF_ACCOUNT");
    }
    String account(UUID id){return "/api/v1/accounts/"+id;}
    Map<String,Object> profile(String email,String first){return Map.of("email",email,"firstName",first,"lastName","Synthetic","phone","900000000");}
    String code(UUID actor){return totp.generateCodeForStep(secrets.get(actor),Instant.now().getEpochSecond()/30);}
    boolean contains(JsonNode rows,String value){for(JsonNode row:rows)if(row.asText().equals(value))return true;return false;}
    void assertAudit(String token,UUID target,String action) throws Exception {
        Reply audit=request("GET",account(target)+"/audit",token,null);assertEquals(200,audit.status());assertTrue(audit.body().isArray());
        boolean found=false;for(JsonNode row:audit.body())if(action.equals(row.path("action").asText())&&target.toString().equals(row.path("entityId").asText()))found=true;
        assertTrue(found,"Authorized audit must record the actual administrative operation");
    }
}
