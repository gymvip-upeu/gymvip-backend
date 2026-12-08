package com.gymvip.saas;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.LoginRequest;
import com.gymvip.entity.Account;
import com.gymvip.repository.AccountRepository;
import com.gymvip.security.TotpService;
import com.gymvip.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@org.springframework.context.annotation.Import(com.gymvip.support.IsolatedPostgresTestConfiguration.class)
@org.springframework.test.context.TestPropertySource(properties={"spring.config.import=","app.seed.dev-defaults-enabled=false"})
@SpringBootTest(properties={"COMPANY_ACTIVATION_URL=https://portal.example.test/activar-empresa", "app.member-access.email-enabled=false"})
@AutoConfigureMockMvc
public class SaasB2B2CIntegrationTest {
    @Autowired org.springframework.context.ApplicationContext staffFixtureContext;


    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AuthService authService;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.gymvip.integration.ApiPeruDevRucClient fiscalProvider;

    private String superAdminToken;
    private String adminToken;
    private String gerenteToken;
    private String memberToken;

    @BeforeEach
    void setUp() {
        com.gymvip.support.IsolatedStaffFixtures.ensure(staffFixtureContext);
        var totp = new TotpService();
        var operator = new Account(UUID.randomUUID(), "platform-" + UUID.randomUUID() + "@example.test",
                passwordEncoder.encode("TestPlatformPassword123!"), Set.of("SUPER_ADMIN"), "ACTIVO", false);
        operator.setMfaEnabled(true);
        operator.setTotpSecret(totp.generateSecret());
        accountRepository.save(operator);
        var challenge = authService.login(new LoginRequest(operator.getEmail(), "TestPlatformPassword123!"),
                "127.0.0.1", "test");
        String code = totp.generateCodeForStep(operator.getTotpSecret(), Instant.now().getEpochSecond() / 30);
        superAdminToken = authService.verifyMfaLogin(challenge.challengeToken(), code, "127.0.0.1", "test").token();
        adminToken = authService.login(new LoginRequest("admin@vipcenterfit.pe", "Admin123!"), "127.0.0.1", "test").token();
        gerenteToken = authService.login(new LoginRequest("gerente@vipcenterfit.pe", "Gerente123!"), "127.0.0.1", "test").token();

        String clientEmail = "socio.saas.test@gymvip.pe";
        if (!accountRepository.existsByEmailIgnoreCase(clientEmail)) {
            accountRepository.save(new Account(
                    UUID.randomUUID(), clientEmail, passwordEncoder.encode("SocioTest123!"),
                    Set.of("CLIENTE"), "ACTIVO", false
            ));
        }
        memberToken = authService.login(new LoginRequest(clientEmail, "SocioTest123!"), "127.0.0.1", "test").token();
    }

    @Test
    void superAdminConsoleStrictlyIsolatedFromGymStaffAndMembers() throws Exception {
        mockMvc.perform(get("/api/v1/platform/metrics").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/platform/metrics").header("Authorization", "Bearer " + gerenteToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/platform/metrics").header("Authorization", "Bearer " + memberToken))
                .andExpect(status().isForbidden());

        var unenrolled = authService.login(new LoginRequest("superadmin@gymvip.pe", "SuperAdmin123!"),
                "127.0.0.1", "test");
        mockMvc.perform(get("/api/v1/platform/metrics").header("Authorization", "Bearer " + unenrolled.token()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MFA_ENROLLMENT_REQUIRED"));

        mockMvc.perform(get("/api/v1/platform/metrics").header("Authorization", "Bearer " + superAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revenueSeparationNotice", containsString("Métricas estrictamente diferenciadas")))
                .andExpect(jsonPath("$.platformMrrPen").isNumber())
                .andExpect(jsonPath("$.gymsRecordedPaymentsVolumePen").isNumber());
    }

    @Test
    @Transactional
    void publicGymShowcaseLegalDocsAndAppReleaseWorkWithoutLogin() throws Exception {
        UUID org = jdbc.queryForObject("SELECT id FROM organizations WHERE code='vip-center-fit'", UUID.class);
        jdbc.update("UPDATE branches SET is_published=FALSE WHERE organization_id=?", org);
        jdbc.update("UPDATE organizations SET is_published=TRUE WHERE id=?", org);
        jdbc.update("UPDATE organization_commercial_profiles SET publish_status='PUBLICADO' WHERE organization_id=?", org);
        mockMvc.perform(get("/api/v1/public/gyms"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].code", not(hasItem("vip-center-fit"))));

        jdbc.update("UPDATE branches SET is_published=TRUE WHERE organization_id=? AND status='ACTIVO'", org);
        mockMvc.perform(get("/api/v1/public/gyms"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(greaterThanOrEqualTo(1))))
                .andExpect(jsonPath("$[*].code", hasItem("vip-center-fit")));

        mockMvc.perform(get("/api/v1/legal/documents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)));

        mockMvc.perform(get("/api/v1/app/releases/latest?platform=ANDROID&currentVersionCode=100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                // The unverified placeholder 200 must not replace the published artifact 20.
                .andExpect(jsonPath("$.versionCode").value(20))
                .andExpect(jsonPath("$.sha256Checksum", matchesPattern("^[0-9a-f]{64}$")))
                .andExpect(jsonPath("$.updateAvailable").value(false))
                .andExpect(jsonPath("$.updateRequired").value(false));
    }

    private String validSyntheticRuc() {
        String prefix=String.format(java.util.Locale.ROOT,"20%08d",new java.security.SecureRandom().nextInt(100_000_000));
        for(int digit=0;digit<10;digit++) {
            String candidate=prefix+digit;
            if(com.gymvip.integration.ApiPeruDevRucClient.validRuc(candidate))return candidate;
        }
        throw new IllegalStateException("No se pudo preparar el RUC sintético de la fixture.");
    }

    private void fiscal(String ruc, String name, String status) {
        org.mockito.Mockito.when(fiscalProvider.lookup(ruc)).thenReturn(new com.gymvip.integration.ApiPeruDevRucClient.Lookup(
                true, "FOUND", false, "Consulta fiscal de prueba", ruc, name, status, "HABIDO", null, Instant.now()));
    }

    private Map<String,Object> direct(String ruc, String email) {
        var body = new java.util.HashMap<String,Object>();
        body.put("requestId",UUID.randomUUID());
        body.put("ruc",ruc);
        body.put("commercialName","Gym de prueba");
        body.put("city","Lima");
        body.put("district","Lima");
        body.put("contactName","Contacto");
        body.put("contactEmail",email);
        body.put("contactPhone","999000000");
        body.put("estimatedMembers",0);
        body.put("contactAuthorized",true);
        return body;
    }

    private org.springframework.test.web.servlet.ResultActions create(Map<String,Object> body, String auth) throws Exception {
        return mockMvc.perform(post("/api/v1/platform/organizations").header("Authorization","Bearer " + auth)
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(body)));
    }

    @Test
    void directConcurrentRetryRetainsOneProvisionAndRequiresCurrentTermsToActivate() throws Exception {
        String ruc = validSyntheticRuc();
        String legal = "Empresa de prueba " + "x".repeat(170);
        String email = UUID.randomUUID() + "@example.test";
        fiscal(ruc,legal,"ACTIVO");
        var body = direct(ruc,email);
        create(body,adminToken).andExpect(status().isForbidden());
        var gate = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.Callable<MvcResult> submit = () -> {
            gate.await();
            return create(body,superAdminToken).andReturn();
        };
        MvcResult first;
        MvcResult second;
        try (var workers=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a=workers.submit(submit);
            var b=workers.submit(submit);
            gate.countDown();
            first=a.get(30,java.util.concurrent.TimeUnit.SECONDS);
            second=b.get(30,java.util.concurrent.TimeUnit.SECONDS);
        }
        Assertions.assertEquals(Set.of(200,201),new java.util.HashSet<>(
                java.util.List.of(first.getResponse().getStatus(),second.getResponse().getStatus())));
        var response=objectMapper.readTree(first.getResponse().getContentAsByteArray());
        UUID org=UUID.fromString(response.get("organizationId").asText());
        UUID request=UUID.fromString(response.get("requestId").asText());
        Assertions.assertEquals(org.toString(),
                objectMapper.readTree(second.getResponse().getContentAsByteArray()).get("organizationId").asText());
        Assertions.assertEquals(legal,jdbc.queryForObject("SELECT legal_name FROM organizations WHERE id=?",String.class,org));
        Assertions.assertTrue(jdbc.queryForObject("""
                SELECT origin='ADMIN_DIRECT' AND created_by=contact_authorized_by AND NOT legal_accepted AND legal_version IS NULL
                AND representative_evidence IS NULL AND verified_contact_at IS NULL FROM organization_requests WHERE id=? AND estimated_members=0
                """,Boolean.class,request));
        Assertions.assertEquals("PENDIENTE_ACTIVACION",response.get("contactStatus").asText());
        Assertions.assertEquals("PENDIENTE_ACTIVACION",response.get("organizationStatus").asText());
        Assertions.assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM saas_licenses WHERE organization_id=?",Integer.class,org));
        Assertions.assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM accounts WHERE organization_id=?",Integer.class,org));
        UUID invitation=jdbc.queryForObject("SELECT id FROM company_activation_invitations WHERE request_id=?",UUID.class,request);
        Awaitility.await().atMost(java.time.Duration.ofSeconds(10)).until(() ->
                "TEST_DISABLED".equals(jdbc.queryForObject("SELECT email_status FROM company_activation_invitations WHERE id=?",String.class,invitation)));
        jdbc.update("UPDATE company_activation_invitations SET email_status='FAILED' WHERE id=?",invitation);
        create(body,superAdminToken).andExpect(status().isOk()).andExpect(jsonPath("$.emailStatus").value("FAILED"));
        Assertions.assertEquals(invitation,jdbc.queryForObject(
                "SELECT id FROM company_activation_invitations WHERE request_id=?",UUID.class,request));
        body.put("city","Otra ciudad");
        create(body,superAdminToken).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COMMAND_PAYLOAD_CONFLICT"));
        create(direct(ruc,UUID.randomUUID()+"@example.test"),superAdminToken)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COMPANY_ALREADY_EXISTS"));

        String token = UUID.randomUUID().toString().replace("-","").repeat(2);
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        jdbc.update("UPDATE company_activation_invitations SET token_hash=? WHERE request_id=?",hash,request);
        var activation = new java.util.HashMap<String,Object>(Map.of("token",token,"password","ActivacionQA123!"));
        var path="/api/v1/public/company-activation";
        mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(activation)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("LEGAL_ACCEPTANCE_REQUIRED"));
        activation.put("legalAccepted",true);
        activation.put("legalVersion","v-old");
        mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(activation)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LEGAL_VERSION_OUTDATED"));
        activation.put("legalVersion",jdbc.queryForObject("SELECT version FROM legal_document_versions WHERE document_code='TERMS_OF_SERVICE' AND is_active LIMIT 1",String.class));
        mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(activation)))
                .andExpect(status().isNoContent());
        Assertions.assertEquals("ACTIVO",jdbc.queryForObject("SELECT status FROM organizations WHERE id=?",String.class,org));
        mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(activation)))
                .andExpect(status().isConflict());
    }

    @Test
    void simpleApprovalUsesCanonicalNameAndPreservesDeclaredNameAndEvidence() throws Exception {
        String ruc=validSyntheticRuc();
        String canonical="Nombre legal completo de prueba SAC";
        fiscal(ruc,canonical,"ACTIVO");
        var body=direct(ruc,UUID.randomUUID()+"@example.test");
        body.put("businessName","Nombre abreviado");
        body.put("legalAccepted",true);
        var submitted=mockMvc.perform(post("/api/v1/public/company-requests").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(body))).andExpect(status().isCreated()).andReturn();
        String id=objectMapper.readTree(submitted.getResponse().getContentAsByteArray()).get("id").asText();
        var url="/api/v1/platform/company-requests/"+id+"/approve";
        String cmd=objectMapper.writeValueAsString(Map.of("contactAuthorized",true,"requestId",UUID.randomUUID()));
        mockMvc.perform(post(url).header("Authorization","Bearer "+superAdminToken).contentType(MediaType.APPLICATION_JSON)
                .content(cmd)).andExpect(status().isOk()).andExpect(jsonPath("$.contactAuthorized").value(true));
        mockMvc.perform(post(url).header("Authorization","Bearer "+superAdminToken).contentType(MediaType.APPLICATION_JSON)
                .content(cmd)).andExpect(status().isOk()).andExpect(jsonPath("$.requestId").value(id));
        Assertions.assertTrue(jdbc.queryForObject("""
                SELECT r.business_name='Nombre abreviado' AND o.legal_name=? AND r.verified_contact_at IS NULL AND r.representative_evidence IS NULL
                FROM organization_requests r JOIN organizations o ON o.id=r.approved_organization_id WHERE r.id=?
                """, Boolean.class,canonical,UUID.fromString(id)));
    }

    @Test
    void unauthorizedContactInactiveRucAndExistingAccountCannotProvision() throws Exception {
        String ruc=validSyntheticRuc();
        var body=direct(ruc,"admin@vipcenterfit.pe");
        body.put("contactAuthorized",false);
        create(body,superAdminToken).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CONTACT_AUTHORIZATION_REQUIRED"));
        org.mockito.Mockito.verifyNoInteractions(fiscalProvider);
        body.put("contactAuthorized",true);
        fiscal(ruc,"Empresa QA","INACTIVO");
        create(body,superAdminToken).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("FISCAL_NOT_ELIGIBLE"));
        String other=validSyntheticRuc();
        fiscal(other,"Empresa QA","ACTIVO");
        body.put("ruc",other);
        create(body,superAdminToken).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COMMAND_PAYLOAD_CONFLICT"));
        body.put("requestId",UUID.randomUUID());
        create(body,superAdminToken).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONTACT_ACCOUNT_CONFLICT"));
    }

    private void verifyCompany(UUID requestId, String legalName) throws Exception {
        mockMvc.perform(put("/api/v1/platform/company-requests/{id}/verification", requestId)
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(Map.of(
                                "fiscalStatus", "ACTIVO", "fiscalCondition", "HABIDO",
                                "verifiedBusinessName", legalName, "representativeEvidence", "Referencia QA de representación",
                                "contactConfirmed", true, "fiscalSource", "SUNAT_MANUAL",
                                "fiscalCheckedAt", java.time.Instant.now().toString(),
                                "fiscalEvidenceReference", "QA-SUNAT-"+requestId))))
                .andExpect(status().isOk());
    }

    @Test
    void approvedCompanyRemainsPrivateAndLinkExpiresAndIsSingleUse() throws Exception {
        String email = "empresa-" + UUID.randomUUID() + "@example.test";
        String ruc = validSyntheticRuc();
        var submitted = mockMvc.perform(post("/api/v1/public/company-requests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(Map.of(
                                "businessName", "Gimnasio QA", "ruc", ruc, "city", "Lima", "district", "Surco",
                                "contactName", "Contacto QA", "contactEmail", email, "contactPhone", "999000000",
                                "legalAccepted", true))))
                .andExpect(status().isCreated()).andReturn();
        UUID requestId = UUID.fromString(objectMapper.readTree(submitted.getResponse().getContentAsByteArray()).get("id").asText());
        mockMvc.perform(post("/api/v1/platform/company-requests/{id}/approve", requestId)
                        .header("Authorization", "Bearer " + superAdminToken))
                .andExpect(status().isConflict());
        verifyCompany(requestId, "Gimnasio QA");
        mockMvc.perform(post("/api/v1/platform/company-requests/{id}/approve", requestId)
                        .header("Authorization", "Bearer " + superAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APROBADA"))
                .andExpect(jsonPath("$.invitationCode").doesNotExist());
        UUID accountId = jdbc.queryForObject("SELECT id FROM accounts WHERE email = ?", UUID.class, email);
        Integer branches = jdbc.queryForObject("""
                SELECT COUNT(*) FROM branches b JOIN organization_requests r ON b.organization_id = r.approved_organization_id
                WHERE r.id = ?
                """, Integer.class, requestId);
        Assertions.assertEquals(0, branches);

        Assertions.assertEquals("PENDIENTE_ACTIVACION",
                jdbc.queryForObject("SELECT status FROM accounts WHERE id=?",String.class,accountId));
        Assertions.assertEquals("LINK",
                jdbc.queryForObject("SELECT delivery_mode FROM company_activation_invitations WHERE request_id=?",String.class,requestId));
        String token = "a".repeat(64);
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        byte[] payload = objectMapper.writeValueAsBytes(Map.of("token", token, "password", "AccesoEmpresa123!"));
        jdbc.update("UPDATE company_activation_invitations SET token_hash=?,expires_at=NOW()-INTERVAL '1 minute' WHERE request_id=?",hash,requestId);
        mockMvc.perform(post("/api/v1/public/company-activation").contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVITATION_INVALID_OR_EXPIRED"));
        jdbc.update("UPDATE company_activation_invitations SET expires_at=NOW()+INTERVAL '1 hour' WHERE request_id=?",requestId);
        mockMvc.perform(post("/api/v1/public/company-activation").contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/api/v1/public/company-activation").contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/v1/platform/company-requests/{id}/invitation", requestId)
                        .header("Authorization", "Bearer " + superAdminToken))
                .andExpect(status().isConflict());
        Assertions.assertEquals("ACTIVADA",
                jdbc.queryForObject("SELECT status FROM organization_requests WHERE id = ?", String.class, requestId));
        mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsBytes(Map.of("email", email, "password", "AccesoEmpresa123!"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.firstAccessPasswordRequired").value(false))
                .andExpect(jsonPath("$.roles[0]").value("ADMIN_EMPRESA"));
    }

    @Test
    void listingAllGroupPromotionsRequiresStaffWithOrganizationScope() throws Exception {
        mockMvc.perform(get("/api/v1/group-promotions").param("onlyActive", "false"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/group-promotions").param("onlyActive", "false")
                        .header("Authorization", "Bearer " + memberToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/group-promotions").param("onlyActive", "false")
                        .param("organizationId", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/group-promotions").param("onlyActive", "false")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isArray());
    }

    @Test
    void reportsValidateTenantBeforeReadingMetricsOrExporting() throws Exception {
        mockMvc.perform(get("/api/v1/reports")
                        .param("from", "2026-01-01").param("to", "2026-01-02")
                        .header("Authorization", "Bearer " + gerenteToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metrics.memberRegistrations").isNumber())
                .andExpect(jsonPath("$.metrics.announcements").isNumber());

        String otherOrganization = UUID.randomUUID().toString();
        mockMvc.perform(get("/api/v1/reports/export")
                        .param("from", "2026-01-01").param("to", "2026-01-02")
                        .param("format", "xlsx").param("metrics", "memberRegistrations")
                        .param("organizationId", otherOrganization)
                        .header("Authorization", "Bearer " + gerenteToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void fullB2BOnboardingApprovalCommissionLedgerAndExportPortabilityFlow() throws Exception {
        String ruc = validSyntheticRuc();
        Map<String, Object> reqPayload = Map.ofEntries(
                Map.entry("businessName", "Power Zone Fitness SAC"),
                Map.entry("commercialName", "Power Zone Lima"),
                Map.entry("ruc", ruc),
                Map.entry("city", "Lima"),
                Map.entry("district", "Surco"),
                Map.entry("contactName", "Carlos Vega"),
                Map.entry("contactEmail", "onboarding." + UUID.randomUUID().toString().substring(0, 6) + "@powerzone.pe"),
                Map.entry("contactPhone", "+51999111222"),
                Map.entry("branchesCount", 2),
                Map.entry("estimatedMembers", 250),
                Map.entry("requestedPlanCode", "PRO"),
                Map.entry("legalAccepted", true)
        );

        MvcResult createdReq = mockMvc.perform(post("/api/v1/public/company-requests")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reqPayload)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.trackingCode").isNotEmpty())
                .andExpect(jsonPath("$.status").value("RECIBIDA"))
                .andReturn();

        JsonNode reqNode = objectMapper.readTree(createdReq.getResponse().getContentAsString());
        String requestId = reqNode.get("id").asText();
        String tracking = reqNode.get("trackingCode").asText();

        mockMvc.perform(get("/api/v1/public/company-requests/" + tracking))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RECIBIDA"));

        verifyCompany(UUID.fromString(requestId), "Power Zone Fitness SAC");
        MvcResult approved = mockMvc.perform(post("/api/v1/platform/company-requests/" + requestId + "/approve?startTrial=true")
                        .header("Authorization", "Bearer " + superAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APROBADA"))
                .andExpect(jsonPath("$.organizationId").isNotEmpty())
                .andReturn();

        String newOrgId = objectMapper.readTree(approved.getResponse().getContentAsString()).get("organizationId").asText();

        // An estimated branch count is not an entitlement; approval inherits the actual plan.
        Map<String, Object> trial = jdbc.queryForMap("SELECT status,auto_renew,max_branches,max_users,expires_at-started_at AS duration FROM saas_licenses WHERE organization_id=?", UUID.fromString(newOrgId));
        Assertions.assertEquals("TRIAL", trial.get("status"));
        Assertions.assertEquals(false, trial.get("auto_renew"));
        Assertions.assertEquals(14, ((Number) trial.get("duration")).intValue());
        Assertions.assertEquals(jdbc.queryForObject("SELECT max_branches FROM saas_plans WHERE code='PRO'", Integer.class), trial.get("max_branches"));
        Assertions.assertEquals(jdbc.queryForObject("SELECT max_users FROM saas_plans WHERE code='PRO'", Integer.class), trial.get("max_users"));
        Assertions.assertEquals("PENDIENTE_ACTIVACION", jdbc.queryForObject("SELECT status FROM organizations WHERE id=?", String.class, UUID.fromString(newOrgId)));

        mockMvc.perform(post("/api/v1/platform/licenses")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("organizationId", newOrgId,
                                "planCode", "PRO", "status", "TRIAL", "autoRenew", true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.autoRenew").value(false))
                .andExpect(jsonPath("$.maxBranches").value(trial.get("max_branches")));

        mockMvc.perform(post("/api/v1/platform/licenses")
                        .header("Authorization", "Bearer " + gerenteToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("organizationId", newOrgId,
                                "planCode", "PRO", "status", "ACTIVA", "autoRenew", true))))
                .andExpect(status().isForbidden());

        // Arbitrary client-supplied payment status never creates membership commissions.
        mockMvc.perform(post("/api/v1/platform/commission-ledger/calculate")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "organizationId", newOrgId,
                                "operationType", "MEMBERSHIP",
                                "sourceOperationId", UUID.randomUUID(),
                                "paymentStatus", "PENDING",
                                "grossAmountPen", 150.00
                        ))))
                .andExpect(status().isConflict());

        // Claiming PAID without an actual payment is rejected as well.
        UUID settledOpId = UUID.randomUUID();
        mockMvc.perform(post("/api/v1/platform/commission-ledger/calculate")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "organizationId", newOrgId,
                                "operationType", "MEMBERSHIP",
                                "sourceOperationId", settledOpId,
                                "sourceReference", "CULQI-CHG-1001",
                                "paymentStatus", "PAID",
                                "grossAmountPen", 100.00
                        ))))
                .andExpect(status().isConflict());

        // Suspend license -> portable historical export MUST STILL remain accessible
        mockMvc.perform(patch("/api/v1/platform/licenses/" + newOrgId + "/status")
                        .header("Authorization", "Bearer " + superAdminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "planCode", "PRO",
                                "status", "SUSPENDIDA",
                                "notes", "Mora administrativa de prueba"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUSPENDIDA"));

        // Cross-tenant isolation: another gym's gerente CANNOT export newOrgId, and legacy ADMIN CANNOT manage another tenant
        mockMvc.perform(get("/api/v1/platform/export/organization/" + newOrgId)
                        .header("Authorization", "Bearer " + gerenteToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/organization/commercial-profile?organizationId=" + newOrgId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isForbidden());

        // Own-tenant gerente CAN export their organization, and SUPER_ADMIN CAN export suspended newOrgId for portability
        mockMvc.perform(get("/api/v1/platform/export/organization/11111111-1111-4111-8111-111111111111")
                        .header("Authorization", "Bearer " + gerenteToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dataPortabilityGuarantee", containsString("independientemente del estado comercial")));

        mockMvc.perform(get("/api/v1/platform/export/organization/" + newOrgId)
                        .header("Authorization", "Bearer " + superAdminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dataPortabilityGuarantee", containsString("independientemente del estado comercial")));
    }

    @Test
    void customerPhysicalProfileWeeklyPlanNotificationPrefsAndUnverifiedReviewBlockWork() throws Exception {
        // Optional BMI educational endpoint + non-diagnostic notice
        mockMvc.perform(put("/api/v1/member-app/physical-profile")
                        .header("Authorization", "Bearer " + memberToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "heightCm", 174,
                                "weightKg", 72,
                                "primaryGoal", "FUERZA_GENERAL",
                                "experienceLevel", "PRINCIPIANTE",
                                "weeklyAvailabilityDays", 3,
                                "consentSaved", true
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bmiValue").isNumber())
                .andExpect(jsonPath("$.bmiDisclaimer", containsString("no constituye diagnóstico médico")));

        // Default notification preferences never pre-check promotional channels
        mockMvc.perform(get("/api/v1/member-app/notification-preferences")
                        .header("Authorization", "Bearer " + memberToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.channelPushOperational").value(true))
                .andExpect(jsonPath("$.channelPushPromotions").value(false))
                .andExpect(jsonPath("$.channelEmailPromotions").value(false));

        // Account without client membership/attendance CANNOT publish a verified gym review
        mockMvc.perform(post("/api/v1/gyms/11111111-1111-4111-8111-111111111111/reviews")
                        .header("Authorization", "Bearer " + memberToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ratingOverall", 5,
                                "ratingCleanliness", 5,
                                "ratingEquipment", 5,
                                "ratingAttention", 5,
                                "ratingValue", 5,
                                "comment", "Intento de reseña sin vínculo de socio ni asistencias previas."
                        ))))
                .andExpect(status().isForbidden());
    }
}
