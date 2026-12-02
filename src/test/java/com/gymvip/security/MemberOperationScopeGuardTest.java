package com.gymvip.security;

import com.gymvip.entity.Account;
import com.gymvip.entity.BranchEntity;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.BranchRepository;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class MemberOperationScopeGuardTest {
    final AccountRepository accounts=mock(AccountRepository.class);
    final BranchRepository branches=mock(BranchRepository.class);
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final TenantScopeResolver resolver=new TenantScopeResolver(accounts,branches);
    final MemberOperationScopeGuard guard=new MemberOperationScopeGuard(jdbc,resolver);
    final UUID organization=UUID.randomUUID(),branch=UUID.randomUUID(),client=UUID.randomUUID();
    final org.springframework.security.core.Authentication auth=new UsernamePasswordAuthenticationToken("operator",null);
    Account actor(String role){
        Account account=new Account();account.setRoles(Set.of(role));account.setOrganizationId(organization);account.setPrimaryBranchId(branch);
        when(accounts.findByEmailIgnoreCase("operator")).thenReturn(Optional.of(account));
        BranchEntity selected=new BranchEntity();selected.setId(branch);selected.setOrganizationId(organization);selected.setStatus("ACTIVO");
        when(branches.findById(branch)).thenReturn(Optional.of(selected));return account;
    }
    @Test void platformRequiresExplicitCompanyBeforeAnyMemberQuery(){
        actor("SUPER_ADMIN");assertThrows(IllegalArgumentException.class,()->guard.scope(auth,null,branch));verifyNoInteractions(jdbc);
    }
    @Test void platformCanSelectForeignCompanyButRegistrationRequiresItsExplicitBranch(){
        actor("SUPER_ADMIN");UUID foreign=UUID.randomUUID();var scope=guard.scope(auth,foreign,null);
        assertEquals(foreign,scope.organizationId());assertNull(scope.branchId());
        assertThrows(IllegalArgumentException.class,()->guard.registrationBranch(auth,scope));
        assertEquals(branch,guard.registrationBranch(auth,guard.scope(auth,organization,branch)));
    }
    @Test void branchRoleCannotSelectAnotherCompanyOrAnotherBranch(){
        actor("RECEPCION");assertThrows(org.springframework.security.access.AccessDeniedException.class,()->guard.scope(auth,UUID.randomUUID(),null));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->guard.scope(auth,organization,UUID.randomUUID()));verifyNoInteractions(jdbc);
    }
    @SuppressWarnings("unchecked")
    @Test void selectedClientAndInvitationPassOnlyScopedLookup(){
        actor("SUPER_ADMIN");var scope=guard.scope(auth,organization,branch);UUID invitation=UUID.randomUUID();
        when(jdbc.query(anyString(),any(RowMapper.class),any(Object[].class))).thenReturn(List.of(client));
        assertDoesNotThrow(()->guard.requireClient(client,scope,false));
        assertDoesNotThrow(()->guard.requireInvitation(invitation,scope,true));
        verify(jdbc).query(contains("FOR SHARE OF c"),any(RowMapper.class),eq(client),eq(organization),eq(branch),eq(branch));
        verify(jdbc).query(contains("FOR UPDATE OF a"),any(RowMapper.class),eq(invitation),eq(organization),eq(branch),eq(branch));
        verify(jdbc).query(contains("FOR UPDATE OF c"),any(RowMapper.class),eq(invitation),eq(organization),eq(branch),eq(branch));
    }
    @SuppressWarnings("unchecked")
    @Test void foreignClientOrInvitationReturnsGenericNotFoundWithoutBusinessMutation(){
        actor("ADMIN");var scope=guard.scope(auth,null,null);
        when(jdbc.query(anyString(),any(RowMapper.class),any(Object[].class))).thenReturn(List.of());
        var clientError=assertThrows(ResourceNotFoundException.class,()->guard.requireClient(client,scope,true));
        assertThrows(ResourceNotFoundException.class,()->guard.requireInvitation(UUID.randomUUID(),scope,false));
        assertFalse(clientError.getMessage().contains(client.toString()));
        verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
    @SuppressWarnings("unchecked")
    @Test void mutationLocksExistingAccountBeforeClientAndRevalidatesBinding(){
        actor("SUPER_ADMIN");var scope=guard.scope(auth,organization,branch);UUID account=UUID.randomUUID();
        when(jdbc.query(contains("JOIN accounts a"),any(RowMapper.class),any(Object[].class))).thenReturn(List.of(account));
        when(jdbc.query(contains("IS NOT DISTINCT FROM"),any(RowMapper.class),any(Object[].class))).thenReturn(List.of(client));
        guard.requireClient(client,scope,true);
        var order=inOrder(jdbc);
        order.verify(jdbc).query(contains("FOR UPDATE OF a"),any(RowMapper.class),eq(client),eq(organization),eq(branch),eq(branch));
        order.verify(jdbc).query(contains("FOR UPDATE OF c"),any(RowMapper.class),eq(client),eq(organization),eq(branch),eq(branch),eq(account));
    }
    @SuppressWarnings("unchecked")
    @Test void clientWithoutAccountMustStillHaveNullBindingWhenItIsLocked(){
        actor("SUPER_ADMIN");var scope=guard.scope(auth,organization,branch);
        when(jdbc.query(contains("IS NOT DISTINCT FROM"),any(RowMapper.class),any(Object[].class))).thenReturn(List.of(client));
        assertDoesNotThrow(()->guard.requireClient(client,scope,true));
        verify(jdbc).query(contains("IS NOT DISTINCT FROM"),any(RowMapper.class),eq(client),eq(organization),eq(branch),eq(branch),isNull());
    }
    @SuppressWarnings("unchecked")
    @Test void accountRebindDuringLockAcquisitionFailsWithoutRetargeting(){
        actor("SUPER_ADMIN");var scope=guard.scope(auth,organization,branch);UUID oldAccount=UUID.randomUUID();
        when(jdbc.query(contains("JOIN accounts a"),any(RowMapper.class),any(Object[].class))).thenReturn(List.of(oldAccount));
        assertThrows(ResourceNotFoundException.class,()->guard.requireClient(client,scope,true));
        verify(jdbc).query(contains("IS NOT DISTINCT FROM"),any(RowMapper.class),eq(client),eq(organization),eq(branch),eq(branch),eq(oldAccount));
        verify(jdbc,times(2)).query(anyString(),any(RowMapper.class),any(Object[].class));
    }
}
