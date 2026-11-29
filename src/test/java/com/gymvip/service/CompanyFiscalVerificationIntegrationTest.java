package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import com.gymvip.features.organization.application.ApiPeruDevRucClient;
import com.gymvip.features.organization.application.CompanyFiscalVerificationService;
import com.gymvip.saas.repository.SaasPlatformRepository;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@Transactional
class CompanyFiscalVerificationIntegrationTest {
    @Autowired CompanyFiscalVerificationService verification;
    @Autowired SaasPlatformRepository companies;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean ApiPeruDevRucClient provider;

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

    private UUID request() {
        return (UUID) companies.submitCompanyRequest("Empresa de prueba", "Gimnasio de prueba", "20131312955", "Lima",
                "Lima", "Dirección de prueba", "Solicitante de prueba", UUID.randomUUID() + "@example.test",
                "+51999999999", 1, 100, "PRO", "Solicitud de prueba", true, "v2.1-2026-11-29").get("id");
    }

    private String operator(String role) {
        UUID id = UUID.randomUUID();
        String email = id + "@example.test";
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id) VALUES (?,?,?,?)",
                id, email, "unused-in-test", TenantScopeResolver.DEFAULT_ORG_ID);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)", id, role);
        return email;
    }
}
