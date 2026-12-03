package com.gymvip.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** PostgreSQL in CI; no provider calls or local database. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class StaffCompanyContextIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired jakarta.persistence.EntityManager entities;
    @Autowired org.springframework.security.crypto.password.PasswordEncoder passwords;
    UUID company,other,first,second,foreign;
    String platform,administrator,manager,employee,otherEmployee;

    @BeforeEach void fixtures() {
        company=company(); other=company();
        first=branch(company); second=branch(company); foreign=branch(other);
        platform=account(company,first,"SUPER_ADMIN");
        administrator=account(company,first,"ADMIN_EMPRESA");
        manager=account(company,first,"GERENTE_SEDE");
        employee=account(company,second,"ENTRENADOR");
        otherEmployee=account(other,foreign,"ENTRENADOR");
    }

    @Test void listChecksOrganizationAndBranchOnTheServer() throws Exception {
        String body=mvc.perform(get("/api/v1/accounts").param("organizationId",company.toString())
                .with(authenticated(platform,"SUPER_ADMIN"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(body.contains(employee)); assertFalse(body.contains(otherEmployee)); assertFalse(body.contains(platform));
        String branchOnly=mvc.perform(get("/api/v1/accounts").param("organizationId",company.toString()).param("branchId",first.toString())
                .with(authenticated(platform,"SUPER_ADMIN"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(branchOnly.contains(employee));
        mvc.perform(get("/api/v1/accounts").with(authenticated(platform,"SUPER_ADMIN"))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/accounts").param("organizationId",other.toString()).with(authenticated(administrator,"ADMIN_EMPRESA"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/accounts").param("organizationId",company.toString()).param("branchId",foreign.toString())
                .with(authenticated(platform,"SUPER_ADMIN"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/accounts").param("branchId",second.toString()).with(authenticated(manager,"GERENTE_SEDE"))).andExpect(status().isForbidden());
    }

    @Test void legacyStaffUseTheirPersistedPrimaryBranchIncludingHistoricRoleAliases() throws Exception {
        String legacyAdmin=account(null,first,"ADMIN");
        String local=account(null,first,"ENTRENADOR");
        String outside=account(null,foreign,"ENTRENADOR");
        String missing=account(null,null,"RECEPCION");
        String mismatched=account(company,foreign,"RECEPCION");
        String body=mvc.perform(get("/api/v1/accounts").with(authenticated(legacyAdmin,"ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(body.contains(local));
        for (String hidden : List.of(outside,missing,mismatched)) assertFalse(body.contains(hidden));
        mvc.perform(get("/api/v1/accounts").param("organizationId",other.toString()).with(authenticated(legacyAdmin,"ADMIN")))
                .andExpect(status().isForbidden());
        UUID outsideId=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,outside);
        mvc.perform(get("/api/v1/accounts/"+outsideId).with(authenticated(legacyAdmin,"ADMIN")))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/rbac/accounts/"+outsideId+"/branches").with(authenticated(legacyAdmin,"ADMIN")))
                .andExpect(status().isForbidden());
        String unassigned=account(null,null,"ADMIN");
        mvc.perform(get("/api/v1/accounts").with(authenticated(unassigned,"ADMIN")))
                .andExpect(status().isForbidden());
    }

    @Test void creationUsesExplicitCompanyAndActiveBranch() throws Exception {
        String email=UUID.randomUUID()+"@example.test";
        String body=mvc.perform(post("/api/v1/accounts").with(authenticated(platform,"SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(payload(email,"RECEPCION",other,foreign)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.organizationId").value(other.toString()))
                .andExpect(jsonPath("$.primaryBranchId").value(foreign.toString())).andReturn().getResponse().getContentAsString();
        assertFalse(body.contains("passwordHash"));
        entities.flush();
        assertEquals(other,jdbc.queryForObject("SELECT organization_id FROM accounts WHERE email=?",UUID.class,email));
        mvc.perform(post("/api/v1/accounts").with(authenticated(platform,"SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(payload(UUID.randomUUID()+"@example.test","RECEPCION",company,foreign)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/accounts").with(authenticated(platform,"SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(payload(UUID.randomUUID()+"@example.test","RECEPCION",null,first)))
                .andExpect(status().isBadRequest());
    }

    @Test void platformPromotesCompanyAdministratorThroughStepUpBeforeFirstBranchButCompanyCannotEscalate() throws Exception {
        UUID fresh=company();
        String newAdministrator=UUID.randomUUID()+"@example.test";
        mvc.perform(post("/api/v1/accounts").with(authenticated(platform,"SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(payload(newAdministrator,"ADMIN_EMPRESA",fresh,null)))
                .andExpect(status().isForbidden());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM accounts WHERE email=?",Integer.class,newAdministrator));
        String created=mvc.perform(post("/api/v1/accounts").with(authenticated(platform,"SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(payload(newAdministrator,"GERENTE_GENERAL",fresh,null)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.organizationId").value(fresh.toString()))
                .andExpect(jsonPath("$.primaryBranchId").isEmpty()).andReturn().getResponse().getContentAsString();
        UUID target=UUID.fromString(json.readTree(created).path("id").asText());
        var totp=new TotpService();
        String secret=totp.generateSecret();
        String password="FixtureOnlyPlatform!";
        entities.flush();
        jdbc.update("UPDATE accounts SET password_hash=?,mfa_enabled=true,totp_secret=? WHERE email=?",
                passwords.encode(password),secret,platform);
        entities.clear();
        String privilegedRoute="/api/v1/security/privileged/migrate-admin-role";
        mvc.perform(post(privilegedRoute).with(authenticated(platform,"SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                        "accountId",target,"targetRole","ADMIN_EMPRESA","currentPassword","",
                        "mfaCode","","reason","Designación de administrador empresarial"))))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(privilegedRoute).with(authenticated(platform,"SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                        "accountId",target,"targetRole","ADMIN_EMPRESA","currentPassword",password,
                        "mfaCode",totp.generateCodeForStep(secret,java.time.Instant.now().getEpochSecond()/30),
                        "reason","Designación de administrador empresarial"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.organizationId").value(fresh.toString()))
                .andExpect(jsonPath("$.roles[0]").value("ADMIN_EMPRESA"))
                .andExpect(jsonPath("$.primaryBranchId").isEmpty());
        for(String role:List.of("SUPER_ADMIN","SOPORTE_PLATAFORMA","ADMIN_EMPRESA")) {
            mvc.perform(post("/api/v1/accounts").with(authenticated(administrator,"ADMIN_EMPRESA"))
                    .contentType(MediaType.APPLICATION_JSON).content(payload(UUID.randomUUID()+"@example.test",role,company,first)))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(post("/api/v1/accounts").with(authenticated(manager,"GERENTE_SEDE"))
                .contentType(MediaType.APPLICATION_JSON).content(payload(UUID.randomUUID()+"@example.test","ENTRENADOR",company,second)))
                .andExpect(status().isForbidden());
    }

    @Test void optionalBranchAndAssetCodesAreStableAndManualDuplicatesDoNotOverwrite() throws Exception {
        var branch=new LinkedHashMap<String,Object>();
        branch.put("organizationId",company);
        branch.put("name","Sede de prueba");
        branch.put("city","Lima"); branch.put("district","Lima"); branch.put("address","Dirección de prueba");
        var created=mvc.perform(post("/api/v1/enterprise/branches").with(authenticated(administrator,"ADMIN_EMPRESA"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(branch)))
                .andExpect(status().isCreated()).andReturn();
        var record=json.readTree(created.getResponse().getContentAsByteArray());
        UUID branchId=UUID.fromString(record.path("id").asText());
        assertEquals("sede-"+branchId.toString().replace("-",""),record.path("code").asText());
        assertEquals(record.path("code").asText(),jdbc.queryForObject("SELECT code FROM branches WHERE id=?",String.class,branchId));
        branch.put("organizationId",other);
        mvc.perform(post("/api/v1/enterprise/branches").with(authenticated(administrator,"ADMIN_EMPRESA"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(branch))).andExpect(status().isForbidden());

        var asset=new LinkedHashMap<String,Object>();
        asset.put("branchId",first); asset.put("name","Máquina de prueba");
        var added=mvc.perform(post("/api/v1/enterprise/ops/assets").with(authenticated(administrator,"ADMIN_EMPRESA"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(asset)))
                .andExpect(status().isCreated()).andReturn();
        var equipment=json.readTree(added.getResponse().getContentAsByteArray());
        assertEquals("ACT-"+equipment.path("id").asText().replace("-","").toUpperCase(Locale.ROOT),equipment.path("assetCode").asText());
        asset.put("assetCode"," ext-"+UUID.randomUUID()+" ");
        String external=asset.get("assetCode").toString().trim().toUpperCase(Locale.ROOT);
        mvc.perform(post("/api/v1/enterprise/ops/assets").with(authenticated(administrator,"ADMIN_EMPRESA"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(asset)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.assetCode").value(external));
        asset.put("branchId",foreign);
        mvc.perform(post("/api/v1/enterprise/ops/assets").with(authenticated(administrator,"ADMIN_EMPRESA"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(asset))).andExpect(status().isForbidden());
        // Constraint failures invalidate a PostgreSQL transaction. Exercise the collision last.
        asset.put("branchId",first);
        mvc.perform(post("/api/v1/enterprise/ops/assets").with(authenticated(administrator,"ADMIN_EMPRESA"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(asset))).andExpect(status().isConflict());
    }

    @Test void externalBranchCodeIsScopedToItsCompanyAndConflictsAreReported() throws Exception {
        var input = new LinkedHashMap<String,Object>();
        String code = "EXTERNA-" + UUID.randomUUID();
        input.put("code",code);
        input.put("name","Sede externa");
        input.put("city","Lima"); input.put("district","Lima"); input.put("address","Dirección de prueba");
        for (UUID organization : List.of(company,other)) {
            input.put("organizationId",organization);
            mvc.perform(post("/api/v1/enterprise/branches").with(authenticated(platform,"SUPER_ADMIN"))
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(input)))
                    .andExpect(status().isCreated()).andExpect(jsonPath("$.code").value(code.toLowerCase(Locale.ROOT)));
        }
        entities.flush();
        mvc.perform(post("/api/v1/enterprise/branches").with(authenticated(platform,"SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(input)))
                .andExpect(status().isConflict());
    }

    @Test void managerSelectionIsExplicitScopedAndReplayPreservesHistory() throws Exception {
        String path="/api/v1/enterprise/branches/"+first+"/manager";
        String alias=account(company,first,"GERENTE");
        String secondary=account(company,second,"GERENTE_SEDE");
        String unassigned=account(company,second,"GERENTE_SEDE");
        String legacy=account(null,first,"GERENTE_SEDE");
        String alien=account(other,foreign,"GERENTE_SEDE");
        UUID primaryId=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,manager);
        UUID secondaryId=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,secondary);
        UUID legacyId=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,legacy);
        jdbc.update("""
                INSERT INTO account_branch_assignments(id,account_id,organization_id,branch_id,branch_role,status)
                VALUES (?,?,?,?,'GERENTE_SEDE','ACTIVO')
                """,UUID.randomUUID(),secondaryId,company,first);
        var initial=mvc.perform(get(path).param("organizationId",company.toString()).with(authenticated(alias,"GERENTE")))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.revision").value(0)).andReturn();
        var candidates=json.readTree(initial.getResponse().getContentAsByteArray()).path("candidates").toString();
        assertTrue(candidates.contains(manager)); assertTrue(candidates.contains(legacy));
        for(String forbidden:List.of(alias,alien,unassigned,employee,secondary)) assertFalse(candidates.contains(forbidden));

        mvc.perform(put(path).with(authenticated(administrator,"ADMIN_EMPRESA")).contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("managerAccountId",secondaryId,"expectedRevision",0))))
                .andExpect(status().isConflict());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM branch_manager_history WHERE branch_id=?",Integer.class,first));

        mvc.perform(get(path).with(authenticated(manager,"GERENTE_SEDE"))).andExpect(status().isForbidden());
        mvc.perform(get(path).with(authenticated(platform,"SUPER_ADMIN"))).andExpect(status().isBadRequest());
        mvc.perform(get(path).param("organizationId",other.toString()).with(authenticated(administrator,"ADMIN_EMPRESA")))
                .andExpect(status().isForbidden());
        String firstDecision=json.writeValueAsString(Map.of("managerAccountId",primaryId,"expectedRevision",0));
        for(int repeat=0;repeat<2;repeat++)
            mvc.perform(put(path).with(authenticated(administrator,"ADMIN_EMPRESA")).contentType("application/json").content(firstDecision))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.manager.accountId").value(primaryId.toString()))
                    .andExpect(jsonPath("$.revision").value(1));
        mvc.perform(put(path).with(authenticated(alias,"GERENTE")).contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("managerAccountId",legacyId,"expectedRevision",0)))).andExpect(status().isConflict());
        mvc.perform(put(path).with(authenticated(alias,"GERENTE")).contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("managerAccountId",legacyId,"expectedRevision",1))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ASSIGNED")).andExpect(jsonPath("$.revision").value(2));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM branch_manager_history WHERE branch_id=?",Integer.class,first));
        assertTrue(jdbc.queryForObject("""
                SELECT previous_manager_account_id=? AND manager_account_id=? AND assigned_by=(SELECT id FROM accounts WHERE email=?)
                FROM branch_manager_history WHERE branch_id=? AND revision=2
                """,Boolean.class,primaryId,legacyId,alias,first));
        entities.flush();
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE entity_id=? AND action='ASSIGN_BRANCH_MANAGER'",
                Integer.class,first.toString()));
        jdbc.update("UPDATE accounts SET primary_branch_id=? WHERE id=?",second,legacyId);
        mvc.perform(get(path).with(authenticated(administrator,"ADMIN_EMPRESA")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.revision").value(2));
        jdbc.update("UPDATE accounts SET primary_branch_id=?, status='INACTIVO' WHERE id=?",first,legacyId);
        mvc.perform(get(path).with(authenticated(administrator,"ADMIN_EMPRESA")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.revision").value(2));
        jdbc.update("UPDATE organizations SET status='INACTIVO' WHERE id=?",company);
        mvc.perform(get(path).with(authenticated(administrator,"ADMIN_EMPRESA"))).andExpect(status().isForbidden());
    }

    @Test void personnelAuditFollowsSelectedCompany() throws Exception {
        String response=mvc.perform(post("/api/v1/accounts").with(authenticated(platform,"SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(payload(UUID.randomUUID()+"@example.test","ENTRENADOR",other,foreign)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id=json.readTree(response).path("id").asText();
        String local=mvc.perform(get("/api/v1/accounts/audit").param("organizationId",company.toString()).with(authenticated(platform,"SUPER_ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(local.contains(id));
        String right=mvc.perform(get("/api/v1/accounts/audit").param("organizationId",other.toString()).with(authenticated(platform,"SUPER_ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(right.contains(id));
    }

    @Test void branchListRequiresPlatformCompanyAndRejectsOtherCompanyForCorporateUser() throws Exception {
        mvc.perform(get("/api/v1/enterprise/branches").with(authenticated(platform,"SUPER_ADMIN"))).andExpect(status().isBadRequest());
        String right=mvc.perform(get("/api/v1/enterprise/branches").param("organizationId",other.toString()).with(authenticated(platform,"SUPER_ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(right.contains(foreign.toString())); assertFalse(right.contains(first.toString()));
        mvc.perform(get("/api/v1/enterprise/branches").param("organizationId",other.toString()).with(authenticated(administrator,"ADMIN_EMPRESA")))
                .andExpect(status().isForbidden());
    }

    @Test void memberAndPurePlatformAccountsDoNotConsumeTheCorporateStaffLimit() {
        UUID quotaCompany=company(),quotaBranch=branch(quotaCompany);
        UUID author=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,platform);
        jdbc.update("""
            INSERT INTO commercial_changes(id,organization_id,version,status,motive,terms_text,percentage_rate,
                max_branches,max_users,effective_at,proposed_by)
            VALUES (?,?,1,'APPLIED','Prueba de cupos','Cuentas empresariales de prueba',0.03,10,1,NOW()-INTERVAL '1 day',?)
            """,UUID.randomUUID(),quotaCompany,author);
        String mixed=account(quotaCompany,quotaBranch,"SUPER_ADMIN");
        account(quotaCompany,quotaBranch,"SOPORTE_PLATAFORMA");
        account(quotaCompany,quotaBranch,"CLIENTE");
        account(quotaCompany,quotaBranch,"CLIENTE");
        UUID mixedId=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,mixed);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,'ADMIN_EMPRESA')",mixedId);
        assertEquals(1,jdbc.queryForObject("""
            SELECT COUNT(*) FROM accounts a WHERE a.organization_id=? AND a.status='ACTIVO'
            AND EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id
                AND r.role_id NOT IN ('CLIENTE','SUPER_ADMIN','SOPORTE_PLATAFORMA'))
            """,Integer.class,quotaCompany));
        // Last statement deliberately exercises the database limit; the test transaction is rolled back.
        assertThrows(org.springframework.dao.DataAccessException.class,()->account(quotaCompany,quotaBranch,"ENTRENADOR"));
    }

    @Test void commercialProfileNeverFallsBackToThePlatformAccountCompany() throws Exception {
        mvc.perform(get("/api/v1/organization/commercial-profile").with(authenticated(platform,"SUPER_ADMIN")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/organization/commercial-profile").param("organizationId",other.toString()).with(authenticated(platform,"SUPER_ADMIN")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.organizationId").value(other.toString()));
        String payload=json.writeValueAsString(Map.of("organizationId",other,"slug","perfil-"+UUID.randomUUID(),
                "headline","Perfil empresa B","publishStatus","BORRADOR"));
        mvc.perform(put("/api/v1/organization/commercial-profile").param("organizationId",other.toString())
                .with(authenticated(platform,"SUPER_ADMIN")).contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isOk());
        assertEquals("Perfil empresa B",jdbc.queryForObject("SELECT headline FROM organization_commercial_profiles WHERE organization_id=?",String.class,other));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM organization_commercial_profiles WHERE organization_id=?",Integer.class,company));
        mvc.perform(put("/api/v1/organization/commercial-profile").param("organizationId",company.toString())
                .with(authenticated(platform,"SUPER_ADMIN")).contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/organization/commercial-profile").param("organizationId",other.toString())
                .with(authenticated(administrator,"ADMIN_EMPRESA"))).andExpect(status().isForbidden());
    }

    @Test void officialReviewReplyChecksBothCompanyAndManagersAssignedBranch() throws Exception {
        UUID review=UUID.randomUUID(); String member=account(company,second,"CLIENTE");
        UUID author=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,member);
        jdbc.update("""
            INSERT INTO gym_reviews(id,organization_id,branch_id,author_account_id,rating_overall,rating_cleanliness,
                rating_equipment,rating_attention,rating_value,comment,verified_eligibility_source,status)
            VALUES (?,?,?,?,4,4,4,4,4,'Reseña de prueba','MEMBERSHIP_HISTORY','PUBLICADA')
            """,review,company,second,author);
        String body="{\"replyText\":\"Respuesta oficial de prueba\"}";
        mvc.perform(post("/api/v1/gyms/"+company+"/reviews/"+review+"/reply").with(authenticated(manager,"GERENTE_SEDE"))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/gyms/"+other+"/reviews/"+review+"/reply").with(authenticated(platform,"SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/gyms/"+company+"/reviews/"+review+"/reply").with(authenticated(platform,"SUPER_ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
    }

    private org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.UserRequestPostProcessor authenticated(String email,String role) {
        var authorities=new java.util.ArrayList<org.springframework.security.core.GrantedAuthority>();
        authorities.add(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_"+role));
        PermissionCatalog.resolvePermissions(Set.of(role)).forEach(permission -> authorities.add(
                new org.springframework.security.core.authority.SimpleGrantedAuthority(permission)));
        return user(email).authorities(authorities.toArray(org.springframework.security.core.GrantedAuthority[]::new));
    }

    private String payload(String email,String role,UUID organization,UUID branch) throws Exception {
        Map<String,Object> request=new LinkedHashMap<>();
        request.put("email",email);request.put("password","StaffTestOnly123!");request.put("role",role);
        request.put("organizationId",organization);request.put("branchId",branch);
        return json.writeValueAsString(request);
    }
    private UUID company() {
        UUID id=UUID.randomUUID(); jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,?)",id,id.toString(),"Empresa de personal"); return id;
    }
    private UUID branch(UUID company) {
        UUID id=UUID.randomUUID(); jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,?)",id,company,id.toString(),"Sede de personal"); return id;
    }
    private String account(UUID company,UUID branch,String role) {
        UUID id=UUID.randomUUID(); String email=id+"@example.test";
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id) VALUES (?,?,?,?,?)",id,email,"unused-test-hash",company,branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,role);return email;
    }
}
