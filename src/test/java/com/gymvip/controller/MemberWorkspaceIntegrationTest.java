package com.gymvip.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.LoginRequest;
import com.gymvip.dto.RegisterClientRequest;
import com.gymvip.dto.MembershipQuoteRequest;
import com.gymvip.dto.MembershipSaleRequest;
import com.gymvip.dto.CreatePlanRequest;
import com.gymvip.service.AuthService;
import com.gymvip.service.ClientService;
import com.gymvip.service.MemberWorkspaceService;
import com.gymvip.service.CoverageService;
import com.gymvip.service.MembershipService;
import com.gymvip.service.PlanService;
import com.gymvip.exception.ConflictException;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.MediaType;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@org.springframework.context.annotation.Import(com.gymvip.support.IsolatedPostgresTestConfiguration.class)
@org.springframework.test.context.TestPropertySource(properties={"spring.config.import=","app.seed.dev-defaults-enabled=false"})
@SpringBootTest @AutoConfigureMockMvc
@WithMockUser(username="admin@vipcenterfit.pe",roles="ADMIN")
class MemberWorkspaceIntegrationTest {
    @Autowired org.springframework.context.ApplicationContext staffFixtureContext;

    @Autowired MemberWorkspaceService workspace;
    @Autowired MembershipService memberships;
    @Autowired PlanService plans;
    @Autowired ClientService clients;
    @Autowired CoverageService coverage;
    @Autowired AuthService auth;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired Clock clock;
    private static final String ACTOR="admin@vipcenterfit.pe";
    MemberWorkspaceService.Registered member;
    UUID plan;
    @BeforeEach void createFixtures() {
        com.gymvip.support.IsolatedStaffFixtures.ensure(staffFixtureContext);
        String doc=String.valueOf(10000000+new java.security.SecureRandom().nextInt(89999999));
        var request=new RegisterClientRequest("DemoMiembro",UUID.randomUUID().toString().substring(0,8),LocalDate.of(1990,1,1),"PE","DNI",doc,"999888777","member-"+UUID.randomUUID()+"@example.test");
        member=workspace.register(new MemberWorkspaceService.Registration(request,"Nota inicial",false),ACTOR);
        plan=plans.createPlan(new CreatePlanRequest("Trimestral miembro "+UUID.randomUUID(),"",90,new BigDecimal("320.00"),"Pesas","Horario regular"),ACTOR).id();
    }
    com.gymvip.dto.MembershipSaleResponse enroll() {
        var quote=memberships.quote(new MembershipQuoteRequest(member.client().id(),plan,MembershipQuoteRequest.Operation.ENROLL));
        return memberships.sell(new MembershipSaleRequest(member.client().id(),plan,MembershipQuoteRequest.Operation.ENROLL,quote.fingerprint(),quote.pricePen(),"EFECTIVO",null,"Pago de prueba",null),UUID.randomUUID().toString(),ACTOR);
    }
    @Test void registrationNotesAndClientRoleArePersistedWithoutLeakingPasswordHash() {
        assertEquals("Nota inicial",workspace.workspace(member.client().id()).get("notes"));
        var access=workspace.provision(member.client().id(),ACTOR);
        assertTrue(access.mustChangePassword());assertTrue(access.temporaryPassword().length()>=12);
        String hash=jdbc.queryForObject("SELECT password_hash FROM accounts WHERE email=?",String.class,access.username());
        assertNotEquals(access.temporaryPassword(),hash);
        assertThrows(ConflictException.class,()->workspace.provision(member.client().id(),ACTOR));
        var login=auth.login(new LoginRequest(access.username(),access.temporaryPassword()),"127.0.0.1","test");
        assertEquals(Set.of("CLIENTE"),login.roles());
    }
    @Test void temporaryAccessCannotReadDataUntilPasswordChangeAndNeverGetsStaffAccess() throws Exception {
        var access=workspace.provision(member.client().id(),ACTOR);
        var login=auth.login(new LoginRequest(access.username(),access.temporaryPassword()),"127.0.0.1","test");
        mvc.perform(get("/api/v1/member-app/me").header("Authorization","Bearer "+login.token())).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/plans").header("Authorization","Bearer "+login.token())).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/member-app/password").header("Authorization","Bearer "+login.token()).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(new MemberWorkspaceService.PasswordChange(access.temporaryPassword(),"NuevaClave1234!")))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/member-app/session").header("Authorization","Bearer "+login.token()).with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous())).andExpect(status().isUnauthorized());
        var fresh=auth.login(new LoginRequest(access.username(),"NuevaClave1234!"),"127.0.0.1","test");
        mvc.perform(get("/api/v1/member-app/me").header("Authorization","Bearer "+fresh.token())).andExpect(status().isOk()).andExpect(jsonPath("$.client.id").value(member.client().id().toString()));
        mvc.perform(get("/api/v1/members/"+member.client().id()).header("Authorization","Bearer "+fresh.token())).andExpect(status().isForbidden());
    }
    @Test void attendanceRequiresPaidCoverageAndDuplicateDayDoesNotCreateAnotherRecord() {
        assertThrows(ConflictException.class,()->workspace.checkIn(member.client().id(),ACTOR));
        enroll();assertEquals(true,workspace.checkIn(member.client().id(),ACTOR).get("recorded"));
        assertEquals(false,workspace.checkIn(member.client().id(),ACTOR).get("recorded"));
        assertEquals(1L,workspace.workspace(member.client().id()).get("attendanceCount"));
    }
    @Test void deactivationStopsAttendanceAndKeepsPaymentHistory() {
        enroll();var detail=clients.getClientById(member.client().id());
        workspace.status(member.client().id(),new MemberWorkspaceService.StatusChange("INACTIVO",detail.version()),ACTOR);
        assertFalse(coverage.verify(member.client().id()).allowed());assertThrows(ConflictException.class,()->workspace.checkIn(member.client().id(),ACTOR));
        assertEquals(1,((List<?>)workspace.workspace(member.client().id()).get("payments")).size());
    }
    @Test void cancelledPeriodStopsCoverageButKeepsPaymentAndAllowsReplacement() {
        var sale=enroll();workspace.cancel(member.client().id(),sale.periodId(),new MemberWorkspaceService.Cancellation("Plan asignado por error"),ACTOR);
        assertFalse(coverage.verify(member.client().id()).allowed());
        assertEquals("CANCELADA",coverage.verify(member.client().id()).state());
        assertEquals(1,((List<?>)workspace.workspace(member.client().id()).get("payments")).size());
        enroll();assertTrue(coverage.verify(member.client().id()).allowed());
        assertEquals(2,((List<?>)workspace.workspace(member.client().id()).get("periods")).size());
    }
    @Test @WithMockUser(username="recepcion@vipcenterfit.pe",roles="RECEPCION")
    void receptionCannotCancelOrDeactivateMember() throws Exception {
        var sale=enroll();
        mvc.perform(post("/api/v1/members/"+member.client().id()+"/periods/"+sale.periodId()+"/cancel").contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Corrección\"}")).andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/members/"+member.client().id()+"/status").contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"INACTIVO\",\"version\":0}")).andExpect(status().isForbidden());
        assertTrue(coverage.verify(member.client().id()).allowed());
    }
    @Test void futureStartUsesPlanDurationAndPaymentNotesAreStored() {
        LocalDate start=LocalDate.now(clock.withZone(ZoneId.of("America/Lima"))).plusDays(5);
        var quote=memberships.quote(new MembershipQuoteRequest(member.client().id(),plan,MembershipQuoteRequest.Operation.ENROLL,start));
        assertEquals(start.plusDays(90),quote.endExclusive());
        memberships.sell(new MembershipSaleRequest(member.client().id(),plan,MembershipQuoteRequest.Operation.ENROLL,quote.fingerprint(),quote.pricePen(),"YAPE","OP-123","Pago anticipado",start),UUID.randomUUID().toString(),ACTOR);
        assertEquals("PENDIENTE",coverage.verify(member.client().id()).state());
        assertEquals("Pago anticipado",jdbc.queryForObject("SELECT notes FROM payment_records r JOIN memberships m ON m.id=r.membership_id WHERE m.client_id=?",String.class,member.client().id()));
    }
    @Test @org.springframework.security.test.context.support.WithAnonymousUser
    void firstAccessCanReadAndVerifyConsentsWithoutWriteLock() throws Exception {
        var access = workspace.provision(member.client().id(), ACTOR);
        var login = auth.login(new LoginRequest(access.username(), access.temporaryPassword()), "127.0.0.1", "qa-test");
        mvc.perform(get("/api/v1/member-app/consents").header("Authorization", "Bearer " + login.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.termsAccepted").value(false));
        mvc.perform(post("/api/v1/member-app/consents").header("Authorization", "Bearer " + login.token())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(
                        new MemberWorkspaceService.ConsentRequest(true, true, true, "borrador-mobile-v1"))))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/member-app/consents").header("Authorization", "Bearer " + login.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.termsAccepted").value(true))
                .andExpect(jsonPath("$.privacyAcknowledged").value(true)).andExpect(jsonPath("$.whatsappConsent").value(true))
                .andExpect(jsonPath("$.documentVersion").value("borrador-mobile-v1"));
        mvc.perform(get("/api/v1/member-app/inbox").header("Authorization", "Bearer " + login.token()))
                .andExpect(status().isForbidden());
    }
    @Test @org.springframework.security.test.context.support.WithAnonymousUser
    void inboxReadPersistsForOwnClientAndStaffCannotAccess() throws Exception {
        var access = workspace.provision(member.client().id(), ACTOR);
        workspace.changePassword(access.username(), new MemberWorkspaceService.PasswordChange(access.temporaryPassword(), "NuevaClave1234!"));
        var login = auth.login(new LoginRequest(access.username(), "NuevaClave1234!"), "127.0.0.1", "qa-test");
        String inbox = mvc.perform(get("/api/v1/member-app/inbox").header("Authorization", "Bearer " + login.token()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String item = json.readTree(inbox).get(0).get("id").asText();
        mvc.perform(get("/api/v1/member-app/inbox").header("Authorization", "Bearer " + login.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == '" + item + "')].isRead").value(org.hamcrest.Matchers.contains(false)));
        mvc.perform(post("/api/v1/member-app/inbox/" + item + "/read").header("Authorization", "Bearer " + login.token()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/member-app/inbox").header("Authorization", "Bearer " + login.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == '" + item + "')].isRead").value(org.hamcrest.Matchers.contains(true)));
        for (String role : List.of("ADMIN", "RECEPCION")) {
            var staff = org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(ACTOR).roles(role);
            mvc.perform(get("/api/v1/member-app/inbox").with(staff)).andExpect(status().isOk());
            mvc.perform(get("/api/v1/member-app/consents").with(staff)).andExpect(status().isForbidden());
        }
    }
    @Test void memberStatusRejectsConcurrentVersion() {
        var current=clients.getClientById(member.client().id());
        workspace.status(member.client().id(),new MemberWorkspaceService.StatusChange("INACTIVO",current.version()),ACTOR);
        assertThrows(ConflictException.class,()->workspace.status(member.client().id(),new MemberWorkspaceService.StatusChange("ACTIVO",current.version()),ACTOR));
    }

    @Test void deletionPersistsRealFlywayHistoryRevokesSessionsAndReusesTrackingCode() {
        UUID clientId = member.client().id();
        var access = workspace.provision(clientId, ACTOR);
        auth.login(new LoginRequest(access.username(), access.temporaryPassword()), "127.0.0.1", "arco-test");
        UUID accountId = jdbc.queryForObject("SELECT account_id FROM clients WHERE id=?", UUID.class, clientId);
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM sessions WHERE account_id=?", Long.class, accountId));

        var result = workspace.requestAccountDeletion(clientId, "Solicitud sintética del titular");

        assertEquals("REGISTRADA", result.status());
        assertTrue(result.accessRevoked());
        assertTrue(result.sessionsPurged());
        assertEquals("INACTIVO", jdbc.queryForObject("SELECT status FROM clients WHERE id=?", String.class, clientId));
        assertEquals("INACTIVO", jdbc.queryForObject("SELECT status FROM accounts WHERE id=?", String.class, accountId));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM sessions WHERE account_id=?", Long.class, accountId));
        var history = jdbc.queryForMap("""
                SELECT change_id,actor_email,field_name,previous_value,new_value,changed_at_utc
                FROM client_changes WHERE client_id=? AND actor_email='SISTEMA_LPDP'
                """, clientId);
        assertNotNull(history.get("change_id"));
        assertEquals("status", history.get("field_name"));
        assertEquals("ACTIVO", history.get("previous_value"));
        assertEquals("INACTIVO_EXPEDIENTE_" + result.trackingCode(), history.get("new_value"));
        assertNotNull(history.get("changed_at_utc"));

        var repeated = workspace.requestAccountDeletion(clientId, "Reintento sintético");
        assertEquals("YA_REGISTRADA", repeated.status());
        assertEquals(result.trackingCode(), repeated.trackingCode());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM client_changes WHERE client_id=? AND actor_email='SISTEMA_LPDP'", Long.class, clientId));
    }
}
