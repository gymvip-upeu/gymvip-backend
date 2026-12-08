package com.gymvip.controller;

import com.gymvip.integration.ApiPeruDevRucClient;
import com.gymvip.service.*;
import com.gymvip.repository.*;
import com.gymvip.security.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.MediaType;
import java.time.Instant;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({CompanyFiscalVerificationController.class,SaasPlatformController.class,PublicCompanyRucController.class,PublicSaasController.class})
@Import({SecurityConfig.class,TokenAuthenticationFilter.class})
class CompanyFiscalVerificationHttpTest {
    @Autowired MockMvc mvc;
    @MockitoBean CompanyFiscalVerificationService fiscal;
    @MockitoBean CompanyOnboardingCommandService commands;
    @MockitoBean CompanyRucLookupService rucLookup;
    @MockitoBean SaasPlatformRepository platform;
    @MockitoBean CompanyInvitationService invitations;
    @MockitoBean AccountRepository accounts;
    @MockitoBean SessionRepository sessions;
    @MockitoBean JwtService jwt;
    @MockitoBean B2CExperienceRepository experience;
    @MockitoBean AffiliationPushService affiliationPush;
    final UUID id=UUID.randomUUID();
    String base(){return "/api/v1/platform/company-requests/"+id;}
    @Test void publicTrialPolicyIsReadOnlyAndDoesNotPromiseActivationBasedExpiry() throws Exception {
        mvc.perform(get("/api/v1/public/saas-trial-policy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultDurationDays").value(14))
                .andExpect(jsonPath("$.startsAt").value("LICENSE_CREATION"))
                .andExpect(jsonPath("$.approvalRequired").value(true))
                .andExpect(jsonPath("$.contactActivationRequired").value(true))
                .andExpect(jsonPath("$.automaticRenewal").value(false));
        verifyNoInteractions(platform, invitations, affiliationPush, experience);
    }
    @Test void publicLookupAcceptsAnonymousPostAndUsesRemoteAddress() throws Exception {
        String ruc = "20131312955";
        when(rucLookup.publicLookup(ruc,"127.0.0.1")).thenReturn(new ApiPeruDevRucClient.Lookup(false,
                "RATE_LIMITED",true,"Reintenta más tarde.",null,null,null,null,null,Instant.now()));
        when(rucLookup.retryAfter("127.0.0.1")).thenReturn(42L);
        mvc.perform(post("/api/v1/public/company-ruc/lookup").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Forwarded-For","198.51.100.24").content("{\"ruc\":\"20131312955\"}"))
                .andExpect(status().isTooManyRequests()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(header().string("Retry-After","42")).andExpect(jsonPath("$.retryable").value(true))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }
    @Test void missingConfigurationIsAStable503AndCachedSuccessExposesOriginalTime() throws Exception {
        when(fiscal.verify("root",id)).thenReturn(new ApiPeruDevRucClient.Lookup(false,"PROVIDER_NOT_CONFIGURED",false,"Configura el proveedor.","20131312955",null,null,null,null,Instant.now()));
        mvc.perform(post(base()+"/verify-ruc").with(user("root").roles("SUPER_ADMIN")))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("PROVIDER_NOT_CONFIGURED")).andExpect(header().string("Cache-Control","no-store"));
        Instant at=Instant.parse("2026-12-02T10:00:00Z");
        when(fiscal.verify("root",id)).thenReturn(new ApiPeruDevRucClient.Lookup(true,"FOUND",false,"ok","20131312955","Empresa QA","ACTIVO","HABIDO",null,at).asCached(at.plusSeconds(120)));
        mvc.perform(post(base()+"/verify-ruc").with(user("root").roles("SUPER_ADMIN")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.cached").value(true)).andExpect(jsonPath("$.cacheAgeSeconds").value(120)).andExpect(jsonPath("$.source").value("APIPERUDEV"));
    }
    @ParameterizedTest @ValueSource(strings={"ADMIN_EMPRESA","SOPORTE_PLATAFORMA","CLIENTE"})
    void nonPlatformRolesCannotConsumeQuotaOrReadHistory(String role) throws Exception {
        mvc.perform(post(base()+"/verify-ruc").with(user("operator").roles(role))).andExpect(status().isForbidden());
        mvc.perform(get(base()+"/fiscal-checks").with(user("operator").roles(role))).andExpect(status().isForbidden());verifyNoInteractions(fiscal);
    }
    @Test void manualReviewPassesActualSourceTimeAndReferenceThroughExistingEndpoint() throws Exception {
        when(fiscal.recordReview(eq("root"),eq(id),any())).thenReturn(Map.of("status","RECIBIDA"));
        mvc.perform(put(base()+"/verification").with(user("root").roles("SUPER_ADMIN")).contentType(MediaType.APPLICATION_JSON).content("""
            {"fiscalStatus":"ACTIVO","fiscalCondition":"HABIDO","verifiedBusinessName":"Empresa QA",
             "representativeEvidence":"Representación revisada QA","contactConfirmed":false,
             "fiscalSource":"SUNAT_MANUAL","fiscalCheckedAt":"2026-12-02T10:00:00Z","fiscalEvidenceReference":"SUNAT-QA-0001"}
            """)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        verify(fiscal).recordReview(eq("root"),eq(id),argThat(review->!review.contactConfirmed()&&review.fiscalSource().equals("SUNAT_MANUAL")
                &&review.fiscalCheckedAt().equals(Instant.parse("2026-12-02T10:00:00Z"))&&review.fiscalEvidenceReference().equals("SUNAT-QA-0001")));
        verifyNoInteractions(platform);
    }
}
