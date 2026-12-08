package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import com.gymvip.integration.ApiPeruDevRucClient;
import com.gymvip.service.CompanyFiscalVerificationService;
import com.gymvip.repository.SaasPlatformRepository;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.UUID;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
class CompanyFiscalVerificationIntegrationTest {
    @Autowired CompanyFiscalVerificationService verification;
    @Autowired SaasPlatformRepository companies;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean CompanyRucLookupService provider;
    final List<UUID> requests=new ArrayList<>(),operators=new ArrayList<>();
    @AfterEach void cleanup(){
        for(UUID id:requests){
            jdbc.update("DELETE FROM audit_events WHERE entity_name='CompanyFiscalCheck' AND entity_id IN (SELECT id::text FROM company_fiscal_checks WHERE request_id=?)",id);
            jdbc.update("DELETE FROM audit_events WHERE entity_name='OrganizationRequest' AND entity_id=?",id.toString());
            jdbc.update("DELETE FROM company_fiscal_checks WHERE request_id=?",id);jdbc.update("DELETE FROM organization_requests WHERE id=?",id);
        }
        operators.forEach(id->{jdbc.update("DELETE FROM audit_events WHERE actor_email=(SELECT email FROM accounts WHERE id=?)",id);jdbc.update("DELETE FROM accounts WHERE id=?",id);});
    }

    @Test
    void fiscalResultIsAuditedAndCachedWithoutApprovingRepresentativeOrContact() {
        String operator = operator("SUPER_ADMIN");
        UUID request = request();
        when(provider.lookup("20131312955")).thenReturn(new ApiPeruDevRucClient.Lookup(true, "FOUND", false,
                "Consulta registrada", "20131312955", "Empresa de prueba", "ACTIVO", "HABIDO", "Lima", Instant.now()));

        assertTrue(verification.verify(operator, request).success());
        assertTrue(verification.verify(operator, request).success());
        verify(provider, times(1)).lookup("20131312955");
        assertEquals(1, verification.history(operator, request).size());
        var saved = jdbc.queryForMap("SELECT * FROM organization_requests WHERE id=?", request);
        assertEquals("ACTIVO", saved.get("fiscal_status"));
        assertEquals("RECIBIDA", saved.get("status"));
        assertNull(saved.get("verified_contact_at"));
        assertNull(saved.get("representative_evidence"));
        assertNull(saved.get("approved_organization_id"));
        assertThrows(ConflictException.class, () -> companies.approveAndProvisionCompanyRequest(request, operator, false));
    }

    @Test
    void companyAndSupportCannotAccessFiscalHistoryOrConsumeQuota() {
        UUID request = request();
        String company = operator("ADMIN_EMPRESA");
        String support = operator("SOPORTE_PLATAFORMA");
        assertThrows(AccessDeniedException.class, () -> verification.verify(company, request));
        assertThrows(AccessDeniedException.class, () -> verification.history(support, request));
        verifyNoInteractions(provider);
    }

    @Test
    void providerFailureLeavesApprovalEvidencePending() {
        String operator = operator("SUPER_ADMIN");
        UUID request = request();
        when(provider.lookup("20131312955")).thenReturn(new ApiPeruDevRucClient.Lookup(false, "PROVIDER_UNAVAILABLE", true,
                "Proveedor no disponible", "20131312955", null, null, null, null, Instant.now()));
        assertFalse(verification.verify(operator, request).success());
        assertEquals("PROVIDER_UNAVAILABLE", verification.history(operator, request).getFirst().get("code"));
        assertNull(jdbc.queryForMap("SELECT fiscal_reviewed_at FROM organization_requests WHERE id=?", request).get("fiscal_reviewed_at"));
    }

    @Test void manualEvidenceHasSourceDateActorReferenceAndDoesNotAutomaticallyConfirmContact(){
        String operator=operator("SUPER_ADMIN");UUID request=request();Instant checked=Instant.now().minusSeconds(120);
        verification.recordReview(operator,request,new CompanyFiscalVerificationService.Review("ACTIVO","HABIDO","Empresa de prueba","Representación QA revisada",false,"SUNAT_MANUAL",checked,"SUNAT-QA-0001"));
        var history=verification.history(operator,request).getFirst();assertEquals("SUNAT_MANUAL",history.get("source"));assertEquals("SUNAT-QA-0001",history.get("fiscalEvidenceReference"));
        assertNotNull(history.get("checkedBy"));assertNotNull(history.get("checkedAt"));
        var row=jdbc.queryForMap("SELECT verified_contact_at,status,approved_organization_id FROM organization_requests WHERE id=?",request);
        assertNull(row.get("verified_contact_at"));assertNull(row.get("approved_organization_id"));assertEquals("RECIBIDA",row.get("status"));
        assertThrows(ConflictException.class,()->companies.approveAndProvisionCompanyRequest(request,operator,false));verifyNoInteractions(provider);
    }
    @Test void requestChangedDuringExternalLookupIsNotOverwritten(){
        String operator=operator("SUPER_ADMIN");UUID request=request();
        when(provider.lookup("20131312955")).thenAnswer(call->{
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            jdbc.update("UPDATE organization_requests SET status='RECHAZADA',updated_at_utc=NOW() WHERE id=?",request);
            return new ApiPeruDevRucClient.Lookup(true,"FOUND",false,"ok","20131312955","Empresa de prueba","ACTIVO","HABIDO","Lima",Instant.now());
        });
        assertThrows(ConflictException.class,()->verification.verify(operator,request));
        assertTrue(verification.history(operator,request).isEmpty());assertEquals("RECHAZADA",jdbc.queryForObject("SELECT status FROM organization_requests WHERE id=?",String.class,request));
    }
    @Test void completeCurrentAttributedEvidenceAllowsApprovalWhileStaleEvidenceDoesNot(){
        String operator=operator("SUPER_ADMIN");UUID request=request();
        String prefix="20"+String.format(Locale.ROOT,"%08d",Math.floorMod(UUID.randomUUID().getLeastSignificantBits(),100_000_000L));
        String ruc=java.util.stream.IntStream.range(0,10).mapToObj(n->prefix+n).filter(ApiPeruDevRucClient::validRuc).findFirst().orElseThrow();
        jdbc.update("UPDATE organization_requests SET ruc=? WHERE id=?",ruc,request);
        verification.recordReview(operator,request,new CompanyFiscalVerificationService.Review("ACTIVO","HABIDO","Empresa de prueba","Representación QA revisada",true,"SUNAT_MANUAL",Instant.now().minusSeconds(60),"SUNAT-QA-0002"));
        new TransactionTemplate(transactions).executeWithoutResult(tx->{
            var approved=companies.approveAndProvisionCompanyRequest(request,operator,false);assertEquals("APROBADA",approved.get("status"));tx.setRollbackOnly();
        });
        jdbc.update("UPDATE company_fiscal_checks SET checked_at=CURRENT_TIMESTAMP-INTERVAL '25 hours' WHERE request_id=?",request);
        assertThrows(ConflictException.class,()->companies.approveAndProvisionCompanyRequest(request,operator,false));
    }

    @Test void approvalDoesNotGrantEstimatedBranchesBeyondTheSelectedPlan() {
        String operator = operator("SUPER_ADMIN");
        UUID request = request();
        String prefix = "20" + String.format(Locale.ROOT, "%08d", Math.floorMod(UUID.randomUUID().getLeastSignificantBits(), 100_000_000L));
        String ruc = java.util.stream.IntStream.range(0, 10).mapToObj(n -> prefix + n).filter(ApiPeruDevRucClient::validRuc).findFirst().orElseThrow();
        jdbc.update("UPDATE organization_requests SET ruc=?,requested_plan_code='STARTER',branches_count=100 WHERE id=?", ruc, request);
        verification.recordReview(operator, request, new CompanyFiscalVerificationService.Review("ACTIVO", "HABIDO", "Empresa de prueba", "Representación QA revisada", true, "SUNAT_MANUAL", Instant.now().minusSeconds(60), "SUNAT-QA-LIMITS"));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            UUID organization = (UUID) companies.approveAndProvisionCompanyRequest(request, operator, true).get("organizationId");
            var license = jdbc.queryForMap("SELECT max_branches,max_users,auto_renew FROM saas_licenses WHERE organization_id=?", organization);
            assertEquals(jdbc.queryForObject("SELECT max_branches FROM saas_plans WHERE code='STARTER'", Integer.class), license.get("max_branches"));
            assertEquals(jdbc.queryForObject("SELECT max_users FROM saas_plans WHERE code='STARTER'", Integer.class), license.get("max_users"));
            assertEquals(false, license.get("auto_renew"));
            assertEquals(100, jdbc.queryForObject("SELECT branches_count FROM organization_requests WHERE id=?", Integer.class, request));
            jdbc.update("UPDATE saas_licenses SET auto_renew=DEFAULT WHERE organization_id=?", organization);
            assertEquals(false, jdbc.queryForObject("SELECT auto_renew FROM saas_licenses WHERE organization_id=?", Boolean.class, organization));
            assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                    () -> jdbc.update("UPDATE saas_licenses SET auto_renew=TRUE WHERE organization_id=?", organization));
            tx.setRollbackOnly();
        });
    }

    private UUID request() {
        UUID id=(UUID) companies.submitCompanyRequest("Empresa de prueba", "Gimnasio de prueba", "20131312955", "Lima",
                "Lima", "Dirección de prueba", "Solicitante de prueba", UUID.randomUUID() + "@example.test",
                "+51999999999", 1, 100, "PRO", "Solicitud de prueba", true, "v2.1-2026-11-29").get("id");requests.add(id);return id;
    }

    private String operator(String role) {
        UUID id = UUID.randomUUID();
        operators.add(id);
        String email = id + "@example.test";
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id) VALUES (?,?,?,?)",
                id, email, "unused-in-test", TenantScopeResolver.DEFAULT_ORG_ID);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)", id, role);
        return email;
    }
}
