package com.gymvip.security;

import com.gymvip.entity.Account;
import com.gymvip.entity.BranchEntity;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.BranchRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.access.AccessDeniedException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TenantScopeResolverLegacyCompanyTest {
    final BranchRepository branches=mock(BranchRepository.class);
    final AccountRepository accounts=mock(AccountRepository.class);
    final TenantScopeResolver resolver=new TenantScopeResolver(accounts,branches);
    final UUID companyB=UUID.randomUUID(),branchB=UUID.randomUUID();
    Account actor(String role,UUID organization,UUID primary){
        Account actor=new Account();actor.setRoles(Set.of(role));actor.setOrganizationId(organization);actor.setPrimaryBranchId(primary);return actor;
    }
    BranchEntity branch(UUID id,UUID company,String status){
        var branch=new BranchEntity();branch.setId(id);branch.setOrganizationId(company);branch.setStatus(status);
        when(branches.findById(id)).thenReturn(Optional.of(branch));return branch;
    }
    @ParameterizedTest @ValueSource(strings={"ADMIN","GERENTE","AUDITOR","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION"})
    void legacyNullOrganizationUsesItsPersistedPrimaryCompanyAndCannotAcquireDefault(String role){
        branch(branchB,companyB,"ACTIVO");Account actor=actor(role,null,branchB);
        var scope=resolver.operationalScopeForActor(actor,null,null);
        assertEquals(companyB,scope.organizationId());
        assertEquals(resolver.isCompanyWideRole(actor)?null:branchB,scope.branchId());
        assertEquals(branchB,resolver.operationalScopeForActor(actor,companyB,branchB).branchId());
        assertThrows(AccessDeniedException.class,()->resolver.operationalScopeForActor(actor,TenantScopeResolver.DEFAULT_ORG_ID,null));
        assertThrows(AccessDeniedException.class,()->resolver.effectiveOrganizationId(actor,TenantScopeResolver.DEFAULT_ORG_ID));
    }
    @ParameterizedTest @ValueSource(strings={"ADMIN","GERENTE","AUDITOR","GERENTE_SEDE","RECEPCION"})
    void noOrganizationAndNoPrimaryNeverInventsDefaultCompany(String role){
        Account actor=actor(role,null,null);
        assertThrows(AccessDeniedException.class,()->resolver.effectiveOrganizationId(actor,null));
        assertThrows(AccessDeniedException.class,()->resolver.effectiveOrganizationId(actor,TenantScopeResolver.DEFAULT_ORG_ID));
        assertThrows(AccessDeniedException.class,()->resolver.operationalScopeForActor(actor,null,null));
    }
    @Test void missingInactiveOrOwnerlessPrimaryIsNotAuthoritativeCompanyEvidence(){
        Account actor=actor("ADMIN",null,branchB);
        assertThrows(AccessDeniedException.class,()->resolver.effectiveOrganizationId(actor,null));
        branch(branchB,companyB,"INACTIVO");assertThrows(AccessDeniedException.class,()->resolver.effectiveOrganizationId(actor,null));
        branch(branchB,null,"ACTIVO");assertThrows(AccessDeniedException.class,()->resolver.effectiveOrganizationId(actor,null));
    }
    @ParameterizedTest @ValueSource(strings={"ADMIN","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION"})
    void inconsistentDeclaredCompanyAndPersistedPrimaryFailsClosed(String role){
        branch(branchB,companyB,"ACTIVO");Account actor=actor(role,TenantScopeResolver.DEFAULT_ORG_ID,branchB);
        assertThrows(AccessDeniedException.class,()->resolver.operationalScopeForActor(actor,TenantScopeResolver.DEFAULT_ORG_ID,null));
        assertThrows(AccessDeniedException.class,()->resolver.operationalScopeForActor(actor,companyB,branchB));
    }
    @ParameterizedTest @ValueSource(strings={"ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","AUDITOR"})
    void corporateAccountWithDeclaredCompanyCanChooseActiveVenueDespiteInactivePrimary(String role){
        branch(branchB,companyB,"INACTIVO");UUID active=UUID.randomUUID();branch(active,companyB,"ACTIVO");Account actor=actor(role,companyB,branchB);
        assertEquals(companyB,resolver.operationalScopeForActor(actor,null,null).organizationId());
        assertEquals(active,resolver.operationalScopeForActor(actor,companyB,active).branchId());
    }
    @Test void platformExplicitCompanyDoesNotDependOnItsPersonalCompanyOrPrimary(){
        branch(branchB,companyB,"ACTIVO");Account actor=actor("SUPER_ADMIN",TenantScopeResolver.DEFAULT_ORG_ID,branchB);
        assertEquals(companyB,resolver.operationalScopeForActor(actor,companyB,branchB).organizationId());
        assertThrows(IllegalArgumentException.class,()->resolver.operationalScopeForActor(actor,null,branchB));
        Account unassigned=actor("SUPER_ADMIN",null,null);
        assertEquals(companyB,resolver.operationalScopeForActor(unassigned,companyB,branchB).organizationId());
    }
    @Test void provisionedMemberDerivesCompanyOnlyFromItsUniqueRegisteredClientBranch(){
        branch(branchB,companyB,"ACTIVO");Account member=actor("CLIENTE",null,null);member.setId(UUID.randomUUID());member.setEmail("member@example.test");
        when(accounts.findActiveRegisteredMemberBranches(member.getId(),member.getEmail())).thenReturn(List.of(branchB));
        assertEquals(companyB,resolver.effectiveOrganizationId(member,null));
        assertEquals(branchB,resolver.memberScope(member,branchB).branchId());
        assertThrows(AccessDeniedException.class,()->resolver.memberScope(member,UUID.randomUUID()));
        assertThrows(AccessDeniedException.class,()->resolver.effectiveOrganizationId(member,TenantScopeResolver.DEFAULT_ORG_ID));
        when(accounts.findActiveRegisteredMemberBranches(member.getId(),member.getEmail())).thenReturn(List.of(branchB,UUID.randomUUID()));
        assertThrows(AccessDeniedException.class,()->resolver.effectiveOrganizationId(member,null));
        when(accounts.findActiveRegisteredMemberBranches(member.getId(),member.getEmail())).thenReturn(List.of());
        assertThrows(AccessDeniedException.class,()->resolver.effectiveOrganizationId(member,null));
    }
    @Test void branchRolesWithoutAssignedVenueDoNotAcquireDefaultVenue(){
        Account actor=actor("RECEPCION",TenantScopeResolver.DEFAULT_ORG_ID,null);
        branch(TenantScopeResolver.DEFAULT_BRANCH_ID,TenantScopeResolver.DEFAULT_ORG_ID,"ACTIVO");
        assertThrows(AccessDeniedException.class,()->resolver.effectiveBranchId(actor,null));
    }
}
