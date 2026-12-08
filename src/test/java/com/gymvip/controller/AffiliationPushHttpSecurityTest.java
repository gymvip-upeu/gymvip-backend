package com.gymvip.controller;

import com.gymvip.repository.*;
import com.gymvip.security.*;
import com.gymvip.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;

@WebMvcTest(controllers={PublicSaasController.class,MemberAppController.class},properties={
        "cors.allowed-origins=http://localhost:5173","cors.public-allowed-origins=https://gymvip.vercel.app"})
@Import({SecurityConfig.class,TokenAuthenticationFilter.class})
class AffiliationPushHttpSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean SaasPlatformRepository saas;
    @MockitoBean B2CExperienceRepository b2c;
    @MockitoBean CompanyInvitationService invitations;
    @MockitoBean AffiliationPushService push;
    @MockitoBean MemberWorkspaceService workspace;
    @MockitoBean SupportNoticeService support;
    @MockitoBean AffiliationNoticeService notices;
    @MockitoBean LoyaltyBenefitNoticeService benefitNotices;
    @MockitoBean ScheduleChangeNoticeService scheduleNotices;
    @MockitoBean AttendanceProcessingService attendance;
    @MockitoBean SessionRepository sessions;
    @MockitoBean AccountRepository accounts;
    @MockitoBean JwtService jwt;
    static final String CODE="GYM-1234567890123456789012345678";
    static final String BASE="/api/v1/public/company-requests/"+CODE+"/devices";
    @Test void anonymousConsentSubscriptionValidationAndRevocationHaveNoStore() throws Exception {
        UUID install=UUID.randomUUID(),subscription=UUID.randomUUID();
        when(push.subscribe(eq(CODE),any())).thenReturn(new AffiliationPushService.Subscription(subscription,true));
        when(push.subscription(CODE,install)).thenReturn(new AffiliationPushService.Subscription(subscription,true));
        mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"qa-device\",\"platform\":\"ANDROID\",\"installationId\":\""+install+"\",\"consent\":true}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.subscriptionId").value(subscription.toString()));
        mvc.perform(get(BASE+"/"+install)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        mvc.perform(delete(BASE+"/"+install)).andExpect(status().isNoContent()).andExpect(header().string("Cache-Control","no-store"));
        verify(push).unsubscribe(CODE,install);
    }
    @Test void publicCorsAllowsRealPortalRevocationAndKeepsAdminRoutesSeparate() throws Exception {
        String origin="https://gymvip.vercel.app";
        mvc.perform(options(BASE+"/"+UUID.randomUUID()).header("Origin",origin).header("Access-Control-Request-Method","DELETE"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin",origin)).andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        mvc.perform(options("/api/v1/platform/company-requests").header("Origin",origin).header("Access-Control-Request-Method","GET"))
                .andExpect(status().isForbidden());
        mvc.perform(options(BASE).header("Origin","https://untrusted.example").header("Access-Control-Request-Method","POST"))
                .andExpect(status().isForbidden());
    }
    @Test void enterpriseCannotRegisterDevicesAndSuperAdminUsesPlatformBinding() throws Exception {
        String json="{\"token\":\"qa-device\",\"platform\":\"ANDROID\"}";
        mvc.perform(post("/api/v1/member-app/devices").with(user("enterprise").roles("ADMIN_EMPRESA")).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isForbidden());
        var auth=new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("platform",null,List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_SUPER_ADMIN")));
        auth.setDetails("qa-session");
        when(push.registerAdministrator(eq("platform"),any(),eq("qa-session"))).thenReturn(Map.of("registered",true,"platform","ANDROID"));
        mvc.perform(post("/api/v1/member-app/devices").with(authentication(auth)).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk()).andExpect(jsonPath("$.registered").value(true));
        verify(push).registerAdministrator(eq("platform"),any(),eq("qa-session"));verify(workspace,never()).findOwnClient("platform");
        when(push.unregisterAdministrator(eq("platform"),any(),eq("qa-session"))).thenReturn(Map.of("unregistered",true));
        mvc.perform(post("/api/v1/member-app/devices/unregister").with(authentication(auth)).contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"qa-device\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unregistered").value(true));
        verify(push).unregisterAdministrator(eq("platform"),argThat(device->device.platform()==null&&device.token().equals("qa-device")),eq("qa-session"));
    }
}
