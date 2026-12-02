package com.gymvip.controller;

import com.gymvip.entity.Account;
import com.gymvip.entity.BranchEntity;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.BranchRepository;
import com.gymvip.repository.SessionRepository;
import com.gymvip.security.*;
import com.gymvip.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.*;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real route, method security, tenant resolver and recovery policy; only persistence/delivery are doubled. */
@WebMvcTest({ClientController.class, SupportTicketController.class, DelegatedRecoveryController.class})
@Import({SecurityConfig.class, TokenAuthenticationFilter.class, TenantScopeResolver.class,
        SupportTicketService.class, DelegatedRecoveryService.class,
        org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder.class})
class MigratedStaffAuthorizationHttpTest {
    @Autowired MockMvc mvc;
    @Autowired PasswordEncoder passwords;
    @MockitoBean AccountRepository accounts;
    @MockitoBean BranchRepository branches;
    @MockitoBean SessionRepository sessions;
    @MockitoBean JwtService jwt;
    @MockitoBean JdbcTemplate jdbc;
    @MockitoBean ClientService clients;
    @MockitoBean PasswordResetService reset;
    @MockitoBean AuditService audit;

    final UUID organization = UUID.randomUUID(), branch = UUID.randomUUID();
    final String currentPassword = "current-test-password";

    Account account(String email, String role, UUID org, UUID assignedBranch) {
        var account = new Account(UUID.randomUUID(), email, passwords.encode(currentPassword), Set.of(role), "ACTIVO", true);
        account.setOrganizationId(org);
        account.setPrimaryBranchId(assignedBranch);
        when(accounts.findByEmailIgnoreCase(email)).thenReturn(Optional.of(account));
        when(accounts.findById(account.getId())).thenReturn(Optional.of(account));
        return account;
    }

    void activeBranch(UUID id, UUID org) {
        var selected = new BranchEntity();
        selected.setId(id); selected.setOrganizationId(org); selected.setStatus("ACTIVO");
        when(branches.findById(id)).thenReturn(Optional.of(selected));
    }

    String recoveryBody() {
        return "{\"password\":\"" + currentPassword + "\",\"reason\":\"Solicitud del titular\"}";
    }

    @Test void platformRecoveryUsesMigratedTargetsAuthoritativeBranchCompany() throws Exception {
        account("platform@example.test", "SUPER_ADMIN", UUID.randomUUID(), null);
        var target = account("staff@example.test", "RECEPCION", null, branch);
        activeBranch(branch, organization);
        mvc.perform(post("/api/v1/security/accounts/" + target.getId() + "/recovery")
                .with(user("platform@example.test").roles("SUPER_ADMIN"))
                .param("organizationId", organization.toString()).param("branchId", branch.toString())
                .contentType("application/json").content(recoveryBody()))
                .andExpect(status().isOk());
        verify(reset).requestOwnReset(eq(target.getEmail()), anyString());
    }

    @ParameterizedTest @ValueSource(strings = {"ADMIN", "ADMIN_EMPRESA", "GERENTE", "GERENTE_GENERAL"})
    void companyRecoveryUsesTheSameEffectiveCompanyForActorAndMigratedTarget(String role) throws Exception {
        account("manager@example.test", role, organization, branch);
        var target = account("staff@example.test", "RECEPCION", null, branch);
        activeBranch(branch, organization);
        mvc.perform(post("/api/v1/security/accounts/" + target.getId() + "/recovery")
                .with(user("manager@example.test").roles(role))
                .contentType("application/json").content(recoveryBody()))
                .andExpect(status().isOk());
        verify(reset).requestOwnReset(eq(target.getEmail()), anyString());
    }

    @ParameterizedTest @ValueSource(strings = {"ADMIN", "ADMIN_EMPRESA", "GERENTE", "GERENTE_GENERAL", "AUDITOR", "AUDITOR_EMPRESA"})
    void directoryAllowsNullableOrganizationOnlyThroughTheAssignedActiveBranch(String role) throws Exception {
        account("operator@example.test", role, null, branch);
        activeBranch(branch, organization);
        when(clients.searchClients(any(), any(), any())).thenReturn(Page.empty());
        mvc.perform(get("/api/v1/clients").with(user("operator@example.test").roles(role))
                .param("organizationId", organization.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("totalElements").value(0));
        mvc.perform(get("/api/v1/clients").with(user("operator@example.test").roles(role))
                .param("organizationId", UUID.randomUUID().toString()))
                .andExpect(status().isForbidden());
    }

    @Test void receptionSupportListUsesItsAssignedBranchWithoutInventingCompany() throws Exception {
        account("reception@example.test", "RECEPCION", null, branch);
        activeBranch(branch, organization);
        mvc.perform(get("/api/v1/support/tickets").with(user("reception@example.test").roles("RECEPCION")))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
    }

    @Test void receptionCanCreateSupportOnlyForItsAuthoritativeScope() throws Exception {
        var actor = account("reception@example.test", "RECEPCION", null, branch);
        activeBranch(branch, organization);
        var request = UUID.randomUUID(); var ticketId = UUID.randomUUID();
        var ticket = new HashMap<String,Object>();
        ticket.put("id", ticketId); ticket.put("organizationId", organization); ticket.put("branchId", branch);
        ticket.put("reporterId", actor.getId()); ticket.put("status", "OPEN");
        ticket.put("subject", "Consulta de acceso"); ticket.put("description", "Necesito asistencia con mi acceso");
        when(jdbc.queryForObject(startsWith("SELECT id FROM platform_support_tickets"), eq(UUID.class), eq(actor.getId()), eq(request)))
                .thenReturn(ticketId);
        when(jdbc.queryForList(contains("WHERE id=? AND deleted_at IS NULL"), eq(ticketId))).thenReturn(List.of(ticket));
        mvc.perform(post("/api/v1/support/tickets").with(user(actor.getEmail()).roles("RECEPCION"))
                .contentType("application/json").content("{\"requestId\":\"" + request + "\",\"subject\":\"Consulta de acceso\",\"description\":\"Necesito asistencia con mi acceso\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("id").value(ticketId.toString()));
        mvc.perform(post("/api/v1/support/tickets").with(user(actor.getEmail()).roles("RECEPCION"))
                .contentType("application/json").content("{\"requestId\":\"" + UUID.randomUUID() + "\",\"subject\":\"Consulta de acceso\",\"description\":\"Necesito asistencia con mi acceso\",\"branchId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isForbidden());
    }

    @Test void accountsWithoutAnyAuthoritativeScopeRemainDenied() throws Exception {
        account("operator@example.test", "ADMIN", null, null);
        mvc.perform(get("/api/v1/clients").with(user("operator@example.test").roles("ADMIN")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/support/tickets").with(user("operator@example.test").roles("ADMIN")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(clients);
    }

    @Test void platformCannotRecoverItsOwnAccountOrAnotherPlatformOperator() throws Exception {
        var actor = account("platform@example.test", "SUPER_ADMIN", organization, branch);
        var peer = account("peer@example.test", "SUPER_ADMIN", organization, branch);
        activeBranch(branch, organization);
        for (UUID target : List.of(actor.getId(), peer.getId())) {
            mvc.perform(post("/api/v1/security/accounts/" + target + "/recovery")
                    .with(user(actor.getEmail()).roles("SUPER_ADMIN"))
                    .param("organizationId", organization.toString())
                    .contentType("application/json").content(recoveryBody()))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(reset);
    }

    @Test void recoveryRejectsTargetInAnotherCompanyAndNeverSendsReset() throws Exception {
        account("platform@example.test", "SUPER_ADMIN", null, null);
        var target = account("staff@example.test", "RECEPCION", null, branch);
        activeBranch(branch, UUID.randomUUID());
        mvc.perform(post("/api/v1/security/accounts/" + target.getId() + "/recovery")
                .with(user("platform@example.test").roles("SUPER_ADMIN"))
                .param("organizationId", organization.toString())
                .contentType("application/json").content(recoveryBody()))
                .andExpect(status().isForbidden());
        verifyNoInteractions(reset);
    }

    @Test void recoveryRejectsAnotherBranchInTheSameCompany() throws Exception {
        var selected = UUID.randomUUID();
        account("manager@example.test", "GERENTE_SEDE", organization, selected);
        var target = account("staff@example.test", "RECEPCION", organization, branch);
        activeBranch(branch, organization); activeBranch(selected, organization);
        mvc.perform(post("/api/v1/security/accounts/" + target.getId() + "/recovery")
                .with(user("manager@example.test").roles("GERENTE_SEDE"))
                .contentType("application/json").content(recoveryBody()))
                .andExpect(status().isForbidden());
        verifyNoInteractions(reset);
    }

    @Test void recoveryRejectsInactiveTargetBranchEvenWhenLegacyOrganizationIsMissing() throws Exception {
        account("platform@example.test", "SUPER_ADMIN", null, null);
        var target = account("staff@example.test", "RECEPCION", null, branch);
        activeBranch(branch, organization);
        branches.findById(branch).orElseThrow().setStatus("INACTIVO");
        mvc.perform(post("/api/v1/security/accounts/" + target.getId() + "/recovery")
                .with(user("platform@example.test").roles("SUPER_ADMIN"))
                .param("organizationId", organization.toString())
                .contentType("application/json").content(recoveryBody()))
                .andExpect(status().isForbidden());
        verifyNoInteractions(reset);
    }

    @Test void recoveryRejectsConflictingStoredCompanyAndAssignedBranch() throws Exception {
        account("platform@example.test", "SUPER_ADMIN", null, null);
        var target = account("staff@example.test", "RECEPCION", organization, branch);
        activeBranch(branch, UUID.randomUUID());
        mvc.perform(post("/api/v1/security/accounts/" + target.getId() + "/recovery")
                .with(user("platform@example.test").roles("SUPER_ADMIN"))
                .param("organizationId", organization.toString())
                .contentType("application/json").content(recoveryBody()))
                .andExpect(status().isForbidden());
        verifyNoInteractions(reset);
    }
}
