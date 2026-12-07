package com.gymvip.controller;

import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.SessionRepository;
import com.gymvip.security.*;
import com.gymvip.service.MembershipTransferService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({MembershipTransferController.class,MemberMembershipTransferController.class})
@Import({SecurityConfig.class,TokenAuthenticationFilter.class})
class MembershipTransferSecurityHttpTest {
    @Autowired MockMvc mvc;
    @MockitoBean MembershipTransferService service;
    @MockitoBean AccountRepository accounts;
    @MockitoBean SessionRepository sessions;
    @MockitoBean JwtService jwt;
    @Test void unauthenticatedRequestCannotSeeHistory()throws Exception{
        mvc.perform(get("/api/v1/member/membership-transfers")).andExpect(status().isUnauthorized());verifyNoInteractions(service);
    }
    @Test void clientReachesItsOwnEligibilityThroughRealFilterChain()throws Exception{
        when(service.eligibility("member")).thenReturn(new com.gymvip.dto.MembershipTransfer.Eligibility(null,null,null,null,null,false,"NO_UNAMBIGUOUS_MEMBERSHIP",null,List.of()));
        mvc.perform(get("/api/v1/member/membership-transfers/eligibility").with(user("member").roles("CLIENTE")).accept("application/json"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.reasonCode").value("NO_UNAMBIGUOUS_MEMBERSHIP"));verify(service).eligibility("member");
    }
    @Test void clientCannotReadOrDecideStaffQueue()throws Exception{
        mvc.perform(get("/api/v1/membership-transfers").with(user("member").roles("CLIENTE"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/membership-transfers/"+UUID.randomUUID()+"/decision").with(user("member").roles("CLIENTE"))
            .contentType("application/json").content("{\"status\":\"APROBADA\",\"reason\":\"Verificado\"}")).andExpect(status().isForbidden());verifyNoInteractions(service);
    }
    @Test void staffCannotUseOwnMemberRouteAsAnotherClient()throws Exception{
        mvc.perform(get("/api/v1/member/membership-transfers").with(user("operator").roles("ADMIN_EMPRESA"))).andExpect(status().isForbidden());verifyNoInteractions(service);
    }
    @Test void readPermissionDoesNotPermitPolicyChange()throws Exception{
        mvc.perform(patch("/api/v1/plans/"+UUID.randomUUID()+"/transfer-policy").with(user("reader").authorities(new SimpleGrantedAuthority("plans.read")))
            .contentType("application/json").content("{\"allowed\":true,\"expectedRevision\":0,\"reason\":\"Verificado\"}")).andExpect(status().isForbidden());verifyNoInteractions(service);
    }
    @Test void policyReadUsesItsOwnPermissionWithoutMembershipRenew()throws Exception{
        UUID plan=UUID.randomUUID();when(service.policy("reader",null,plan)).thenReturn(new com.gymvip.dto.MembershipTransfer.Policy(false,0));
        mvc.perform(get("/api/v1/plans/"+plan+"/transfer-policy").with(user("reader").authorities(new SimpleGrantedAuthority("plans.read"))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.allowed").value(false));verify(service).policy("reader",null,plan);
    }
    @Test void membershipRenewPermissionReachesScopedService()throws Exception{
        UUID company=UUID.randomUUID();when(service.list("operator",company,null)).thenReturn(List.of());
        mvc.perform(get("/api/v1/membership-transfers").param("organizationId",company.toString()).with(user("operator").authorities(new SimpleGrantedAuthority("memberships.renew"))))
            .andExpect(status().isOk());verify(service).list("operator",company,null);
    }
    @Test void policyWriteUsesPlansManageWithoutUnrelatedMembershipPermission()throws Exception{
        UUID plan=UUID.randomUUID(),company=UUID.randomUUID();
        mvc.perform(patch("/api/v1/plans/"+plan+"/transfer-policy").param("organizationId",company.toString())
            .with(user("operator").authorities(new SimpleGrantedAuthority("plans.manage"))).contentType("application/json")
            .content("{\"allowed\":true,\"expectedRevision\":0,\"reason\":\"Verificado\"}")).andExpect(status().isOk());
        verify(service).setPolicy(eq("operator"),eq(company),eq(plan),eq(new com.gymvip.dto.MembershipTransfer.PolicyChange(true,0,"Verificado")));
    }
}
