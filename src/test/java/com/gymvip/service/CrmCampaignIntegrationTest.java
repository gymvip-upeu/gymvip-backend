package com.gymvip.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real HTTP authorization and committed PostgreSQL journals, only in the disposable QA database. */
@SpringBootTest(properties = {"spring.config.import=", "comms.push.enabled=false"})
@Import(com.gymvip.support.IsolatedPostgresTestConfiguration.class)
@AutoConfigureMockMvc
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CrmCampaignIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired CrmCampaignService campaigns;

    private final UUID organization = UUID.randomUUID(), branch = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID(), member = UUID.randomUUID(), client = UUID.randomUUID();
    private final String email = actor + "@example.test", memberEmail = member + "@example.test";
    private LocalDate today;

    @BeforeEach
    void fixtures() {
        assertEquals("gymvip_test_jorge", jdbc.queryForObject("SELECT current_schema()", String.class));
        today = LocalDate.now(ZoneId.of("America/Lima"));
        jdbc.update("INSERT INTO organizations(id,code,name,status) VALUES(?,?,?,'ACTIVO')", organization, organization.toString(), "Campañas QA");
        jdbc.update("INSERT INTO branches(id,organization_id,code,name,status) VALUES(?,?,?,?,'ACTIVO')", branch, organization, branch.toString(), "Sede QA");
        account(actor, email, "ADMIN_EMPRESA");
        account(member, memberEmail, "CLIENTE");
        jdbc.update("INSERT INTO clients(id,account_id,branch_id,member_code,first_name,last_name,birth_date,status) VALUES(?,?,?,?,'Socio','Sintético',DATE '1990-01-01','ACTIVO')", client, member, branch, client.toString().substring(0,16));
    }

    private void account(UUID id, String login, String role) {
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,status) VALUES(?,?,'unused-synthetic-fixture',?,?,'ACTIVO')", id, login, organization, branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)", id, role);
    }

    private RequestPostProcessor staff(String... roles) {
        var authorities = new ArrayList<SimpleGrantedAuthority>();
        for (String role : roles) authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
        for (String permission : List.of("members.read", "communications.read", "communications.configure")) authorities.add(new SimpleGrantedAuthority(permission));
        return user(email).authorities(authorities);
    }

    private ResultActions command(UUID id, Map<String,Object> value, RequestPostProcessor identity) throws Exception {
        return mvc.perform(post(id == null ? "/api/v1/crm/campaigns" : "/api/v1/crm/campaigns/" + id + "/commands")
                .param("organizationId", organization.toString()).param("branchId", branch.toString())
                .with(identity).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(value)));
    }

    private Map<String,Object> operation(String action, int revision) {
        return new HashMap<>(Map.of("requestId", UUID.randomUUID(), "expectedRevision", revision, "action", action,
                "title", "Campaña sintética QA", "message", "Novedad voluntaria de la sede de prueba.", "segment", "ALL",
                "expiresOn", today.plusDays(1).toString(), "reason", "Validación sintética QA", "confirmed", true));
    }

    private UUID draft() throws Exception {
        return UUID.fromString(body(command(null, operation("CREATE", 0), staff("ADMIN_EMPRESA")).andExpect(status().isOk())).path("campaignId").asText());
    }

    private JsonNode body(ResultActions response) throws Exception {
        return json.readTree(response.andReturn().getResponse().getContentAsString());
    }

    private Map<String,Object> consent(boolean enabled, int revision) {
        return new HashMap<>(Map.of("requestId", UUID.randomUUID(), "expectedRevision", revision, "enabled", enabled,
                "expectedClientId", client, "expectedOrganizationId", organization, "expectedBranchId", branch,
                "confirmed", true, "policyVersion", "CRM_IN_APP_V1"));
    }

    private ResultActions consent(Map<String,Object> value) throws Exception {
        return mvc.perform(post("/api/v1/member-app/crm-campaign-consent").with(user(memberEmail).roles("CLIENTE"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(value)));
    }

    private CrmCampaignService.Feed feed() {
        return campaigns.ownFeed(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
                memberEmail, "unused", List.of(new SimpleGrantedAuthority("ROLE_CLIENTE"))));
    }

    private ResultActions audience() throws Exception {
        return mvc.perform(get("/api/v1/crm/campaigns/audience").param("organizationId", organization.toString())
                .param("branchId", branch.toString()).param("segment", "ALL").with(staff("ADMIN_EMPRESA")));
    }

    @Test
    void loyaltyDoesNotImplyCampaignConsentAndExactConsentReplayDoesNotDuplicateEvents() throws Exception {
        jdbc.update("INSERT INTO loyalty_balances(client_id,enrolled,points_balance,lifetime_points,tier_level,revision) VALUES(?,true,0,0,'BRONCE',1)", client);
        assertFalse(feed().preference().enabled());
        assertTrue(feed().items().isEmpty());
        audience().andExpect(status().isOk()).andExpect(jsonPath("$.eligibleCount").value(0));
        var value = consent(true, 0);
        consent(value).andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(1));
        consent(value).andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(1));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaign_consent_events WHERE client_id=?", Integer.class, client));
        audience().andExpect(status().isOk()).andExpect(jsonPath("$.eligibleCount").value(1));
    }

    @Test
    void revocationAndReacceptanceNeverResurrectAnOldPublication() throws Exception {
        consent(consent(true,0)).andExpect(status().isOk());
        UUID id = draft();
        command(id, operation("PUBLISH",0), staff("ADMIN_EMPRESA")).andExpect(status().isOk());
        assertEquals(1, feed().items().size());
        consent(consent(false,1)).andExpect(status().isOk());
        assertTrue(feed().items().isEmpty());
        consent(consent(true,2)).andExpect(status().isOk());
        assertTrue(feed().items().isEmpty());
        assertEquals(1, jdbc.queryForObject("SELECT consent_revision FROM crm_campaign_recipients WHERE campaign_id=? AND client_id=?", Integer.class, id, client));
        assertEquals(3, feed().preference().revision());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaign_events WHERE campaign_id=?", Integer.class, id));
    }

    @Test
    void exactCreateAndPublishReplayOnceButChangedBodyAndStaleRevisionConflict() throws Exception {
        consent(consent(true,0)).andExpect(status().isOk());
        var create = operation("CREATE",0);
        UUID id = UUID.fromString(body(command(null,create,staff("ADMIN_EMPRESA")).andExpect(status().isOk())).path("campaignId").asText());
        command(null,create,staff("ADMIN_EMPRESA")).andExpect(status().isOk()).andExpect(jsonPath("$.campaignId").value(id.toString()));
        var changed = new HashMap<>(create); changed.put("message", "Otro contenido sintético para el mismo intento.");
        command(null,changed,staff("ADMIN_EMPRESA")).andExpect(status().isConflict());
        var publish = operation("PUBLISH",0);
        command(id,publish,staff("ADMIN_EMPRESA")).andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(1));
        command(id,publish,staff("ADMIN_EMPRESA")).andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(1));
        command(id,operation("PUBLISH",0),staff("ADMIN_EMPRESA")).andExpect(status().isConflict());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaigns WHERE organization_id=?", Integer.class, organization));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaign_recipients WHERE campaign_id=?", Integer.class, id));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaign_events WHERE campaign_id=?", Integer.class, id));
    }

    @Test
    void emptyPublicationRollsBackItsCommandAndCanBeRetriedAfterVoluntaryConsent() throws Exception {
        UUID id = draft(); var publish = operation("PUBLISH",0);
        command(id,publish,staff("ADMIN_EMPRESA")).andExpect(status().isConflict());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaign_commands WHERE actor_account_id=? AND request_id=?", Integer.class, actor, publish.get("requestId")));
        assertEquals("DRAFT", jdbc.queryForObject("SELECT status FROM crm_campaigns WHERE id=?", String.class,id));
        consent(consent(true,0)).andExpect(status().isOk());
        command(id,publish,staff("ADMIN_EMPRESA")).andExpect(status().isOk());
        assertEquals(1, feed().items().size());
    }

    @Test
    void cancellationRemovesTheFeedButPreservesThePublicationAndHistory() throws Exception {
        consent(consent(true,0)).andExpect(status().isOk()); UUID id = draft();
        command(id,operation("PUBLISH",0),staff("ADMIN_EMPRESA")).andExpect(status().isOk());
        command(id,operation("CANCEL",1),staff("ADMIN_EMPRESA")).andExpect(status().isOk());
        assertTrue(feed().items().isEmpty());
        assertEquals(1, jdbc.queryForObject("SELECT recipient_count FROM crm_campaigns WHERE id=?", Integer.class,id));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaign_recipients WHERE campaign_id=?", Integer.class,id));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaign_events WHERE campaign_id=?", Integer.class,id));
        command(id,operation("EDIT",2),staff("ADMIN_EMPRESA")).andExpect(status().isConflict());
    }

    @ParameterizedTest
    @CsvSource({"SUPER_ADMIN,true", "AUDITOR_EMPRESA,true", "SOPORTE_PLATAFORMA,false"})
    void platformAndAuditNeverManageEvenWithAllAuthorities(String role, boolean canRead) throws Exception {
        UUID id = draft();
        jdbc.update("DELETE FROM account_roles WHERE account_id=?", actor);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)",actor,role);
        var read = mvc.perform(get("/api/v1/crm/campaigns").param("organizationId",organization.toString())
                .param("branchId",branch.toString()).with(staff(role)));
        if (canRead) read.andExpect(status().isOk()).andExpect(jsonPath("$.canManage").value(false));
        else read.andExpect(status().isForbidden());
        var preview=mvc.perform(get("/api/v1/crm/campaigns/audience").param("organizationId",organization.toString())
                .param("branchId",branch.toString()).param("segment","ALL").with(staff(role)));
        var detail=mvc.perform(get("/api/v1/crm/campaigns/{id}",id).param("organizationId",organization.toString())
                .param("branchId",branch.toString()).with(staff(role)));
        if(canRead) {
            preview.andExpect(status().isOk()).andExpect(jsonPath("$.eligibleCount").value(0));
            detail.andExpect(status().isOk()).andExpect(jsonPath("$.canManage").value(false));
        } else {
            preview.andExpect(status().isForbidden()); detail.andExpect(status().isForbidden());
        }
        command(null,operation("CREATE",0),staff(role)).andExpect(status().isForbidden());
        command(id,operation("CANCEL",0),staff(role)).andExpect(status().isForbidden());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaign_commands WHERE actor_account_id=?",Integer.class,actor));
    }

    @Test
    void combinedPlatformRoleStillCannotManageAndMissingReadAuthorityCannotWrite() throws Exception {
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,'SUPER_ADMIN')", actor);
        command(null,operation("CREATE",0),staff("ADMIN_EMPRESA","SUPER_ADMIN")).andExpect(status().isForbidden());
        jdbc.update("DELETE FROM account_roles WHERE account_id=? AND role_id='SUPER_ADMIN'",actor);
        command(null,operation("CREATE",0),user(email).authorities(new SimpleGrantedAuthority("ROLE_ADMIN_EMPRESA"),new SimpleGrantedAuthority("communications.configure"))).andExpect(status().isForbidden());
    }

    @Test
    void consentRejectsAnotherScopeOrPolicyWithoutCreatingAnOptIn() throws Exception {
        var wrongScope=consent(true,0); wrongScope.put("expectedBranchId",UUID.randomUUID());
        consent(wrongScope).andExpect(status().isConflict());
        var wrongPolicy=consent(true,0); wrongPolicy.put("policyVersion","LOYALTY_V1");
        consent(wrongPolicy).andExpect(status().isBadRequest());
        assertFalse(feed().preference().enabled());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaign_consent_events WHERE client_id=?",Integer.class,client));
    }

    @ParameterizedTest
    @CsvSource({"0,false", "250,false", "251,true"})
    void publicationChecksItsRealConsentedAudienceAndRollsBackRejectedBatches(int count, boolean exceeds) throws Exception {
        // The extra accounts and clients are unique to this case; loyalty alone is never used as consent.
        jdbc.update("""
                WITH a AS (
                    INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,status)
                    SELECT md5(? || n)::uuid,md5(? || n) || '@example.test','unused-synthetic-fixture',?,?,'ACTIVO'
                    FROM generate_series(1,?) n RETURNING id
                ), c AS (
                    INSERT INTO clients(id,account_id,branch_id,member_code,first_name,last_name,birth_date,status)
                    SELECT id,id,?,left(replace(id::text,'-',''),16),'Socio','Audiencia QA',DATE '1990-01-01','ACTIVO' FROM a RETURNING id
                ), r AS (
                    INSERT INTO account_roles(account_id,role_id) SELECT id,'CLIENTE' FROM a
                )
                INSERT INTO crm_campaign_preferences(client_id,organization_id,branch_id,enabled,revision)
                SELECT id,?,?,true,1 FROM c
                """, organization.toString(),organization.toString(),organization,branch,count,branch,organization,branch);
        audience().andExpect(status().isOk()).andExpect(jsonPath("$.eligibleCount").value(count))
                .andExpect(jsonPath("$.exceedsLimit").value(exceeds)).andExpect(jsonPath("$.limit").value(250));
        UUID id=draft(); var publish=operation("PUBLISH",0);
        var response=command(id,publish,staff("ADMIN_EMPRESA"));
        if(count==250) {
            response.andExpect(status().isOk());
            assertEquals(250,jdbc.queryForObject("SELECT recipient_count FROM crm_campaigns WHERE id=?",Integer.class,id));
            assertEquals(250,jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaign_recipients WHERE campaign_id=?",Integer.class,id));
        } else {
            response.andExpect(status().isConflict());
            assertEquals("DRAFT",jdbc.queryForObject("SELECT status FROM crm_campaigns WHERE id=?",String.class,id));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaign_recipients WHERE campaign_id=?",Integer.class,id));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaign_events WHERE campaign_id=?",Integer.class,id));
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM crm_campaign_commands WHERE actor_account_id=? AND request_id=?",Integer.class,actor,publish.get("requestId")));
        }
    }
}
