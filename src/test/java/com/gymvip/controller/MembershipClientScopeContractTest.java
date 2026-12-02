package com.gymvip.controller;

import com.gymvip.entity.Account;
import com.gymvip.entity.BranchEntity;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.BranchRepository;
import com.gymvip.repository.MembershipClientScopeRepository;
import com.gymvip.security.TenantScopeResolver;
import com.gymvip.service.MembershipService;
import com.gymvip.service.MembershipClientScopeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Characterization of the real tenant policy before extracting the HTTP guard. */
class MembershipClientScopeContractTest {
    private final UUID client = UUID.randomUUID(), organization = UUID.randomUUID(), branch = UUID.randomUUID();
    private final Account actor = new Account();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AccountRepository accounts = mock(AccountRepository.class);
    private final BranchRepository branches = mock(BranchRepository.class);
    private final MembershipService memberships = mock(MembershipService.class);
    private final Authentication auth = new UsernamePasswordAuthenticationToken("staff@example.test", "unused");
    private MembershipController controller;

    @BeforeEach void setup() {
        actor.setOrganizationId(organization);
        actor.setPrimaryBranchId(branch);
        actor.setRoles(Set.of("RECEPCION"));
        when(accounts.findByEmailIgnoreCase(auth.getName())).thenReturn(Optional.of(actor));
        registerBranch(branch, organization);
        var scopes = new TenantScopeResolver(accounts, branches);
        controller = new MembershipController(memberships,
                new MembershipClientScopeService(new MembershipClientScopeRepository(jdbc), scopes));
    }

    private void registerBranch(UUID id, UUID company) {
        var entity = new BranchEntity();
        entity.setId(id); entity.setOrganizationId(company); entity.setStatus("ACTIVO");
        when(branches.findById(id)).thenReturn(Optional.of(entity));
    }

    private void clientAt(UUID company, UUID venue) {
        Map<String, Object> row = new HashMap<>();
        row.put("organization_id", company); row.put("branch_id", venue);
        when(jdbc.queryForList(anyString(), eq(TenantScopeResolver.DEFAULT_ORG_ID), eq(client))).thenReturn(List.of(row));
    }

    @Test void missingClientNeverReadsMembershipHistory() {
        when(jdbc.queryForList(anyString(), eq(TenantScopeResolver.DEFAULT_ORG_ID), eq(client))).thenReturn(List.of());
        assertThrows(ResourceNotFoundException.class, () -> controller.history(client, auth));
        verifyNoInteractions(memberships);
    }

    @Test void anotherCompanyIsRejectedBeforeReadingHistory() {
        clientAt(UUID.randomUUID(), branch);
        assertThrows(AccessDeniedException.class, () -> controller.history(client, auth));
        verifyNoInteractions(memberships);
    }

    @Test void anotherBranchIsRejectedBeforeReadingHistory() {
        clientAt(organization, UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> controller.history(client, auth));
        verifyNoInteractions(memberships);
    }

    @Test void ownAssignedBranchCanReadHistory() {
        clientAt(organization, branch);
        when(memberships.history(client)).thenReturn(List.of());
        assertEquals(List.of(), controller.history(client, auth));
    }

    @Test void foreignCompanyWithoutClientBranchDoesNotAcquireDefaultBranch() {
        clientAt(organization, null);
        assertThrows(AccessDeniedException.class, () -> controller.history(client, auth));
        verifyNoInteractions(memberships);
    }

    @Test void unassignedHistoricalAccountCannotAcquireDefaultCompany() {
        actor.setOrganizationId(null); actor.setPrimaryBranchId(null);
        registerBranch(TenantScopeResolver.DEFAULT_BRANCH_ID, TenantScopeResolver.DEFAULT_ORG_ID);
        clientAt(TenantScopeResolver.DEFAULT_ORG_ID, null);
        assertThrows(AccessDeniedException.class, () -> controller.history(client, auth));
        verifyNoInteractions(memberships);
    }

    @Test void historicalAccountWithPersistedDefaultBranchRetainsItsCompany() {
        actor.setOrganizationId(null); actor.setPrimaryBranchId(TenantScopeResolver.DEFAULT_BRANCH_ID);
        registerBranch(TenantScopeResolver.DEFAULT_BRANCH_ID, TenantScopeResolver.DEFAULT_ORG_ID);
        clientAt(TenantScopeResolver.DEFAULT_ORG_ID, null);
        when(memberships.history(client)).thenReturn(List.of());
        assertEquals(List.of(), controller.history(client, auth));
    }

    @Test void companyAdministratorAliasRetainsCompanyWideAccess() {
        actor.setRoles(Set.of("ADMIN"));
        clientAt(organization, null);
        when(memberships.history(client)).thenReturn(List.of());
        assertEquals(List.of(), controller.history(client, auth));
    }
}
