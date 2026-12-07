package com.gymvip.controller;

import com.gymvip.entity.Account;
import com.gymvip.entity.BranchEntity;
import com.gymvip.repository.*;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BranchCapacityContractTest {
    final UUID company=UUID.randomUUID();
    final OrganizationRepository companies=mock(OrganizationRepository.class);
    final BranchRepository branches=mock(BranchRepository.class);
    final TenantScopeResolver scopes=mock(TenantScopeResolver.class);
    final UsernamePasswordAuthenticationToken auth=new UsernamePasswordAuthenticationToken("branch@example.test","unused",List.of());
    MockMvc mvc;
    @BeforeEach void fixture(){
        var actor=new Account(UUID.randomUUID(),"branch@example.test","unused",Set.of("ADMIN_EMPRESA"),"ACTIVO",false);
        when(scopes.resolveActor(auth)).thenReturn(actor);
        when(scopes.operationalScopeForActor(actor,company,null)).thenReturn(new TenantScopeResolver.OperationalScope(company,null));
        when(companies.existsById(company)).thenReturn(true);
        when(branches.saveAndFlush(any(BranchEntity.class))).thenAnswer(invocation->invocation.getArgument(0));
        mvc=MockMvcBuilders.standaloneSetup(new EnterpriseController(companies,branches,mock(PlanRepository.class),scopes,mock(AccountRepository.class)))
            .defaultRequest(get("/").accept("application/json")).build();
    }
    String body(String capacity){return "{\"organizationId\":\""+company+"\",\"code\":\"SE-ABC123\",\"name\":\"Centro\",\"city\":\"Lima\",\"district\":\"Lima\",\"address\":\"Calle de prueba\",\"capacity\":"+capacity+"}";}
    @ParameterizedTest @ValueSource(ints={1,100000})
    void integerBoundsAreAcceptedAndExplicitShortCodeIsRetained(int capacity)throws Exception{
        mvc.perform(post("/api/v1/enterprise/branches").principal(auth).contentType("application/json").content(body(Integer.toString(capacity))))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.capacity").value(capacity)).andExpect(jsonPath("$.code").value("se-abc123"));
        verify(branches).saveAndFlush(any(BranchEntity.class));
    }
    @ParameterizedTest @ValueSource(ints={-1,0,100001,Integer.MAX_VALUE})
    void outOfRangeCapacityIsRejectedBeforePersistence(int capacity)throws Exception{
        mvc.perform(post("/api/v1/enterprise/branches").principal(auth).contentType("application/json").content(body(Integer.toString(capacity))))
            .andExpect(status().isBadRequest());verify(branches,never()).saveAndFlush(any());
    }
    @ParameterizedTest @ValueSource(strings={"1.5","100000.1"})
    void decimalCapacityIsRejectedInsteadOfTruncated(String capacity)throws Exception{
        mvc.perform(post("/api/v1/enterprise/branches").principal(auth).contentType("application/json").content(body(capacity)))
            .andExpect(status().isBadRequest());verify(branches,never()).saveAndFlush(any());
    }
    @Test void nullableCapacityPreservesExistingDefault()throws Exception{
        mvc.perform(post("/api/v1/enterprise/branches").principal(auth).contentType("application/json").content(body("null")))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.capacity").value(100));
    }
}
