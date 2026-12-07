package com.gymvip.controller;

import com.gymvip.dto.MembershipTransfer.*;
import com.gymvip.service.MembershipTransferService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MembershipTransferContractTest {
    MembershipTransferService service=mock(MembershipTransferService.class);
    MockMvc mvc;
    String email="transfer@example.test";
    UsernamePasswordAuthenticationToken auth=new UsernamePasswordAuthenticationToken(email,"unused",List.of());
    @BeforeEach void fixture(){mvc=MockMvcBuilders.standaloneSetup(new MembershipTransferController(service),new MemberMembershipTransferController(service)).defaultRequest(get("/").accept("application/json")).build();}
    @Test void eligibilityUsesCurrentActorWithoutClientOrCompanyOverrides()throws Exception{
        when(service.eligibility(email)).thenReturn(new Eligibility(null,null,null,null,null,false,"NO_UNAMBIGUOUS_MEMBERSHIP",null,List.of()));
        mvc.perform(get("/api/v1/member/membership-transfers/eligibility").principal(auth)).andExpect(status().isOk()).andExpect(jsonPath("$.reasonCode").value("NO_UNAMBIGUOUS_MEMBERSHIP"));
        verify(service).eligibility(email);
    }
    @Test void staffListPreservesExplicitCompanyAndBranch()throws Exception{
        UUID company=UUID.randomUUID(),branch=UUID.randomUUID();when(service.list(email,company,branch)).thenReturn(List.of());
        mvc.perform(get("/api/v1/membership-transfers").param("organizationId",company.toString()).param("branchId",branch.toString()).principal(auth)).andExpect(status().isOk()).andExpect(content().json("[]"));
        verify(service).list(email,company,branch);
    }
    @Test void decisionRejectsBlankReasonAndUnknownStatusBeforeService()throws Exception{
        UUID id=UUID.randomUUID();
        mvc.perform(post("/api/v1/membership-transfers/"+id+"/decision").principal(auth).contentType("application/json").content("{\"status\":\"APROBADA\",\"reason\":\" \"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/membership-transfers/"+id+"/decision").principal(auth).contentType("application/json").content("{\"status\":\"ATENDIDA\",\"reason\":\"Verificado\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
    @Test void requestNeedsStableReferenceAndMembership()throws Exception{
        mvc.perform(post("/api/v1/member/membership-transfers").principal(auth).contentType("application/json").content("{\"destinationBranchId\":\""+UUID.randomUUID()+"\",\"reason\":\"Cambio solicitado\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
    @Test void policyChangeRequiresExplicitAllowedValue()throws Exception{
        mvc.perform(patch("/api/v1/plans/"+UUID.randomUUID()+"/transfer-policy").principal(auth).contentType("application/json")
            .content("{\"expectedRevision\":0,\"reason\":\"Revisado\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
