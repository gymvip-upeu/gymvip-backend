package com.gymvip.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.controller.AccountController;
import com.gymvip.controller.AccountSecurityController;
import com.gymvip.entity.Account;
import com.gymvip.exception.GlobalExceptionHandler;
import com.gymvip.mapper.AccountMapper;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.SessionRepository;
import com.gymvip.service.AccountServiceImpl;
import com.gymvip.service.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** HTTP/controller + real service/policy; repositories are mocked, no database needed. */
class CompanyAdminStepUpTest {
    private final AccountRepository accounts = mock(AccountRepository.class);
    private final SessionRepository sessions = mock(SessionRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private final ObjectMapper json = new ObjectMapper();
    private final TotpService totp = new TotpService();
    private final UUID company = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private Account actor;
    private Account target;
    private MockMvc mvc;

    @BeforeEach void setup() {
        var passwords = new BCryptPasswordEncoder(4);
        actor = new Account(UUID.randomUUID(), "operator@example.test", passwords.encode("OnlyForTest!"),
                Set.of("SUPER_ADMIN"), "ACTIVO", false);
        actor.setOrganizationId(company);
        actor.setPrimaryBranchId(branch);
        actor.setMfaEnabled(true);
        actor.setTotpSecret(totp.generateSecret());
        target = new Account(UUID.randomUUID(), "staff@example.test", "unused", Set.of("RECEPCION"), "ACTIVO", false);
        target.setOrganizationId(company);
        target.setPrimaryBranchId(branch);
        when(accounts.findByEmailIgnoreCase(actor.getEmail())).thenReturn(Optional.of(actor));
        when(accounts.findById(target.getId())).thenReturn(Optional.of(target));
        when(accounts.existsActiveOrganization(company)).thenReturn(true);
        when(accounts.existsActiveBranchInOrganization(branch, company)).thenReturn(true);
        when(accounts.save(any(Account.class))).thenAnswer(call -> call.getArgument(0));
        var branches=mock(com.gymvip.repository.BranchRepository.class);
        var assigned=new com.gymvip.entity.BranchEntity();
        assigned.setId(branch);
        assigned.setOrganizationId(company);
        assigned.setStatus("ACTIVO");
        when(branches.findById(branch)).thenReturn(Optional.of(assigned));
        var service = new AccountServiceImpl(accounts, sessions, new AccountMapper(), passwords, audit, null,
                new TenantScopeResolver(accounts,branches));
        mvc = MockMvcBuilders.standaloneSetup(new AccountController(service),
                new AccountSecurityController(accounts, sessions, totp, passwords, service, audit))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test void ordinaryPatchCannotPromoteCompanyAdministratorEvenWithMfaEnabled() throws Exception {
        patchRole("ADMIN_EMPRESA", 403);
        assertEquals(Set.of("RECEPCION"), target.getRoles());
        verify(accounts, never()).save(any());
        verifyNoInteractions(sessions, audit);
    }

    @Test void ordinaryCreationCannotBypassCompanyAdministratorStepUp() throws Exception {
        mvc.perform(post("/api/v1/accounts").principal(authentication()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", "new@example.test", "password", "OnlyForTest!",
                        "role", "ADMIN_EMPRESA", "organizationId", company, "branchId", branch))))
                .andExpect(status().isForbidden());
        verify(accounts, never()).save(any());
        verifyNoInteractions(sessions, audit);
    }

    @ParameterizedTest @ValueSource(strings = {"RECEPCION", "ENTRENADOR", "GERENTE_GENERAL"})
    void ordinaryDelegationOfLowerRolesRemainsAvailable(String role) throws Exception {
        patchRole(role, 200);
        assertEquals(Set.of(role), target.getRoles());
        verify(sessions).deleteByAccountId(target.getId());
    }

    @ParameterizedTest @ValueSource(strings = {"ADMIN_EMPRESA", "ADMIN"})
    void companyAdministratorAndLegacyAliasCanAssignLowerRoleOnlyInOwnCompany(String actorRole) throws Exception {
        actor.setRoles(Set.of(actorRole));
        patchRole("ENTRENADOR", 200);
        target.setOrganizationId(UUID.randomUUID());
        patchRole("RECEPCION", 403);
        assertEquals(Set.of("ENTRENADOR"), target.getRoles());
        verify(accounts, times(1)).save(any());
    }

    @Test void legacyAdminCannotBeIntroducedAsNewAssignment() throws Exception {
        patchRole("ADMIN", 403);
        verify(accounts, never()).save(any());
    }

    @Test void privilegedRouteRequiresPasswordAndTotpBeforeRealServiceMutation() throws Exception {
        migrate("", "", 401);
        assertEquals(Set.of("RECEPCION"), target.getRoles());
        verify(accounts, never()).save(any());
        String validCode = totp.generateCodeForStep(actor.getTotpSecret(), Instant.now().getEpochSecond() / 30);
        migrate("OnlyForTest!", validCode, 200);
        assertEquals(Set.of("ADMIN_EMPRESA"), target.getRoles());
        verify(sessions).deleteByAccountId(target.getId());
        verify(audit).recordEvent(actor.getEmail(), "CHANGE_PRIVILEGED_ROLE", "Account",
                target.getId().toString(), "Designacion autorizada de administrador");
    }

    private UsernamePasswordAuthenticationToken authentication() {
        return new UsernamePasswordAuthenticationToken(actor.getEmail(), null);
    }

    private void patchRole(String role, int expected) throws Exception {
        mvc.perform(patch("/api/v1/accounts/{id}/role", target.getId()).principal(authentication())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("role", role))))
                .andExpect(status().is(expected));
    }

    private void migrate(String password, String code, int expected) throws Exception {
        mvc.perform(post("/api/v1/security/privileged/migrate-admin-role").principal(authentication())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of(
                        "accountId", target.getId(), "targetRole", "ADMIN_EMPRESA", "currentPassword", password,
                        "mfaCode", code, "reason", "Designacion autorizada de administrador"))))
                .andExpect(status().is(expected));
    }
}
