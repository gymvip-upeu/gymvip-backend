package com.gymvip.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.entity.*;
import com.gymvip.repository.*;
import com.gymvip.security.*;
import com.gymvip.service.*;
import com.gymvip.dto.RegisterClientRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.time.LocalDate;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;

@WebMvcTest({ClientGuardianController.class,MemberWorkspaceController.class,MemberActivationController.class})
@Import({SecurityConfig.class,TokenAuthenticationFilter.class,TenantScopeResolver.class,MemberOperationScopeGuard.class})
class LegacyMemberScopeHttpTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean JdbcTemplate jdbc;
    @MockitoBean AccountRepository accounts;
    @MockitoBean BranchRepository branches;
    @MockitoBean SessionRepository sessions;
    @MockitoBean JwtService jwt;
    @MockitoBean ClientGuardianService guardians;
    @MockitoBean MemberWorkspaceService workspace;
    @MockitoBean CoverageService coverage;
    @MockitoBean MemberAccessService access;
    final UUID organization=UUID.randomUUID(),branch=UUID.randomUUID(),client=UUID.randomUUID(),invitation=UUID.randomUUID();
    Account actor(String role){
        var account=new Account();account.setRoles(Set.of(role));account.setOrganizationId(organization);account.setPrimaryBranchId(branch);
        when(accounts.findByEmailIgnoreCase("operator")).thenReturn(Optional.of(account));
        var selected=new BranchEntity();selected.setId(branch);selected.setOrganizationId(organization);selected.setStatus("ACTIVO");
        when(branches.findById(branch)).thenReturn(Optional.of(selected));
        return account;
    }
    @SuppressWarnings("unchecked") void scopedRows(){when(jdbc.query(anyString(),any(RowMapper.class),any(Object[].class))).thenReturn(List.of(client));}
    String guardianBase(){return "/api/v1/clients/"+client+"/guardians";}
    @ParameterizedTest @ValueSource(strings={"SUPER_ADMIN","ADMIN","ADMIN_EMPRESA","GERENTE","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION"})
    void selectedCompanyAndBranchAllowsGuardianRead(String role) throws Exception {
        actor(role);scopedRows();when(guardians.listGuardians(client)).thenReturn(List.of());
        mvc.perform(get(guardianBase()).with(user("operator").roles(role)).param("organizationId",organization.toString()).param("branchId",branch.toString()))
                .andExpect(status().isOk());verify(guardians).listGuardians(client);
    }
    @Test void platformWithoutCompanyNeverReadsOrMutatesGuardians() throws Exception {
        actor("SUPER_ADMIN");
        mvc.perform(get(guardianBase()).with(user("operator").roles("SUPER_ADMIN"))).andExpect(status().isBadRequest());
        mvc.perform(delete(guardianBase()+"/"+UUID.randomUUID()).with(user("operator").roles("SUPER_ADMIN"))).andExpect(status().isBadRequest());
        verifyNoInteractions(jdbc,guardians);
    }
    @Test void foreignMemberNeverReachesGuardianBusinessService() throws Exception {
        actor("SUPER_ADMIN");
        mvc.perform(get(guardianBase()).with(user("operator").roles("SUPER_ADMIN")).param("organizationId",organization.toString()).param("branchId",branch.toString()))
                .andExpect(status().isNotFound());verifyNoInteractions(guardians);
    }
    @Test void receptionCannotChangeCompanyOrBranch() throws Exception {
        actor("RECEPCION");
        mvc.perform(get(guardianBase()).with(user("operator").roles("RECEPCION")).param("organizationId",UUID.randomUUID().toString()))
                .andExpect(status().isForbidden());
        mvc.perform(get(guardianBase()).with(user("operator").roles("RECEPCION")).param("branchId",UUID.randomUUID().toString()))
                .andExpect(status().isForbidden());verifyNoInteractions(jdbc,guardians);
    }
    @ParameterizedTest @ValueSource(strings={"ADMIN","GERENTE","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION"})
    void legacyAccountWithoutOrganizationUsesServerAssignedBranchCompany(String role) throws Exception {
        actor(role).setOrganizationId(null);scopedRows();
        mvc.perform(get(guardianBase()).with(user("operator").roles(role)).param("organizationId",organization.toString()).param("branchId",branch.toString()))
                .andExpect(status().isOk());
        mvc.perform(get(guardianBase()).with(user("operator").roles(role)).param("organizationId",TenantScopeResolver.DEFAULT_ORG_ID.toString()))
                .andExpect(status().isForbidden());
        verify(guardians,times(1)).listGuardians(client);
    }
    @Test void rootMemberRegistrationUsesSelectedBranchAndRequiresOne() throws Exception {
        actor("SUPER_ADMIN");
        var request=new MemberWorkspaceService.Registration(new RegisterClientRequest("Socio","QA",LocalDate.of(1990,1,1),"PE","DNI","12345678","999888777","qa@example.test"),"QA",false);
        when(workspace.register(any(),eq("operator"),eq(branch))).thenReturn(new MemberWorkspaceService.Registered(null,null));
        mvc.perform(post("/api/v1/members").with(user("operator").roles("SUPER_ADMIN")).param("organizationId",organization.toString()).param("branchId",branch.toString())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request))).andExpect(status().isCreated());
        mvc.perform(post("/api/v1/members").with(user("operator").roles("SUPER_ADMIN")).param("organizationId",organization.toString())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request))).andExpect(status().isBadRequest());
        verify(workspace,times(1)).register(any(),eq("operator"),eq(branch));verify(workspace,never()).register(any(),anyString());
    }
    @Test void rootCanReadSelectedWorkspaceAndInvitation() throws Exception {
        actor("SUPER_ADMIN");scopedRows();when(workspace.workspace(client)).thenReturn(Map.of("hasAppAccess",true));when(access.deliveryStatus(invitation)).thenReturn(Map.of("status","QUEUED"));
        mvc.perform(get("/api/v1/members/"+client).with(user("operator").roles("SUPER_ADMIN")).param("organizationId",organization.toString()).param("branchId",branch.toString()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/members/access-invitations/"+invitation).with(user("operator").roles("SUPER_ADMIN")).param("organizationId",organization.toString()).param("branchId",branch.toString()))
                .andExpect(status().isOk());verify(workspace).workspace(client);verify(access).deliveryStatus(invitation);
    }
    @Test void foreignStatusProvisionCancellationAndInvitationNeverReachBusinessServices() throws Exception {
        actor("SUPER_ADMIN");String org=organization.toString(),base="/api/v1/members/"+client;
        mvc.perform(patch(base+"/status").with(user("operator").roles("SUPER_ADMIN")).param("organizationId",org).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"INACTIVO\",\"version\":0}"))
                .andExpect(status().isNotFound());
        mvc.perform(post(base+"/app-access").with(user("operator").roles("SUPER_ADMIN")).param("organizationId",org)).andExpect(status().isNotFound());
        mvc.perform(post(base+"/periods/"+UUID.randomUUID()+"/cancel").with(user("operator").roles("SUPER_ADMIN")).param("organizationId",org).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Cancelación QA\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/members/access-invitations/"+invitation+"/resend").with(user("operator").roles("SUPER_ADMIN")).param("organizationId",org)).andExpect(status().isNotFound());
        verifyNoInteractions(workspace,access);
    }
    @Test void rootSelectedScopeAllowsGuardianAndMemberActionsAndInvitationResend() throws Exception {
        actor("SUPER_ADMIN");scopedRows();String org=organization.toString(),selected=branch.toString(),base="/api/v1/members/"+client;
        mvc.perform(post(guardianBase()).with(user("operator").roles("SUPER_ADMIN")).param("organizationId",org).param("branchId",selected)
                .contentType(MediaType.APPLICATION_JSON).content("{\"fullName\":\"Contacto QA\",\"documentType\":\"DNI\",\"documentNumber\":\"12345678\",\"relationship\":\"PADRE\",\"phone\":\"999888777\"}"))
                .andExpect(status().isCreated());
        UUID guardian=UUID.randomUUID();mvc.perform(delete(guardianBase()+"/"+guardian).with(user("operator").roles("SUPER_ADMIN")).param("organizationId",org).param("branchId",selected)).andExpect(status().isNoContent());
        mvc.perform(patch(base+"/status").with(user("operator").roles("SUPER_ADMIN")).param("organizationId",org).param("branchId",selected)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"INACTIVO\",\"version\":0}"))
                .andExpect(status().isOk());
        mvc.perform(post(base+"/app-access").with(user("operator").roles("SUPER_ADMIN")).param("organizationId",org).param("branchId",selected)).andExpect(status().isOk());
        mvc.perform(post(base+"/attendance").with(user("operator").roles("SUPER_ADMIN")).param("organizationId",org).param("branchId",selected)).andExpect(status().isOk());
        UUID period=UUID.randomUUID();mvc.perform(post(base+"/periods/"+period+"/cancel").with(user("operator").roles("SUPER_ADMIN")).param("organizationId",org).param("branchId",selected)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Cancelación QA\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/members/access-invitations/"+invitation+"/resend").with(user("operator").roles("SUPER_ADMIN")).param("organizationId",org).param("branchId",selected)).andExpect(status().isOk());
        verify(guardians).addGuardian(eq(client),any(),eq("operator"));verify(guardians).removeGuardian(client,guardian,"operator");
        verify(workspace).status(eq(client),any(),eq("operator"));verify(workspace).provision(client,"operator");verify(workspace).checkIn(client,"operator");
        verify(workspace).cancel(eq(client),eq(period),any(),eq("operator"));verify(access).resend(invitation,"operator");
    }
}
