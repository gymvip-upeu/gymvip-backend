package com.gymvip.service;

import com.gymvip.service.AuditService;
import com.gymvip.entity.Account;
import com.gymvip.exception.AccountNotFoundException;
import com.gymvip.mapper.AccountMapper;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.SessionRepository;
import com.gymvip.service.AccountServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class AccountStaffIsolationTest {
    @Test void missingAssignmentDoesNotPlaceTwoStaffInTheSameCompany() {
        var actor = new Account(UUID.randomUUID(),"admin@example.test","hash",Set.of("ADMIN_EMPRESA"),"ACTIVO",false);
        var target = new Account(UUID.randomUUID(),"staff@example.test","hash",Set.of("ENTRENADOR"),"ACTIVO",false);
        org.junit.jupiter.api.Assertions.assertFalse(com.gymvip.security.StaffAccessPolicy.canSee(actor,target));
    }

    @Test void personnelVisibilityUsesActiveBranchOwnershipForBothLegacyCompanies() {
        var branches=mock(com.gymvip.repository.BranchRepository.class);
        var resolver=new com.gymvip.security.TenantScopeResolver(mock(AccountRepository.class),branches);
        var first=new com.gymvip.entity.BranchEntity();
        first.setId(UUID.randomUUID()); first.setOrganizationId(UUID.randomUUID()); first.setStatus("ACTIVO");
        var second=new com.gymvip.entity.BranchEntity();
        second.setId(UUID.randomUUID()); second.setOrganizationId(UUID.randomUUID()); second.setStatus("ACTIVO");
        when(branches.findById(first.getId())).thenReturn(Optional.of(first));
        when(branches.findById(second.getId())).thenReturn(Optional.of(second));
        var actor=new Account(UUID.randomUUID(),"operator@example.test","hash",Set.of("ADMIN"),"ACTIVO",false);
        var target=new Account(UUID.randomUUID(),"staff@example.test","hash",Set.of("RECEPCION"),"ACTIVO",false);
        actor.setPrimaryBranchId(first.getId());
        target.setPrimaryBranchId(first.getId());
        org.junit.jupiter.api.Assertions.assertTrue(com.gymvip.security.StaffAccessPolicy.canSee(actor,target,resolver::staffOrganization));
        target.setPrimaryBranchId(second.getId());
        org.junit.jupiter.api.Assertions.assertFalse(com.gymvip.security.StaffAccessPolicy.canSee(actor,target,resolver::staffOrganization));
        second.setStatus("INACTIVO");
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->resolver.staffOrganization(target));
    }

    @Test
    void personnelOperationsCannotTargetMemberAccounts() {
        var accounts = mock(AccountRepository.class);
        var sessions = mock(SessionRepository.class);
        var mapper = mock(AccountMapper.class);
        var passwords = mock(PasswordEncoder.class);
        var audit = mock(AuditService.class);
        var service = new AccountServiceImpl(accounts, sessions, mapper, passwords, audit,null,new com.gymvip.security.TenantScopeResolver(accounts,mock(com.gymvip.repository.BranchRepository.class)));
        var member = mock(Account.class);
        var memberId = UUID.randomUUID();
        when(member.getRoles()).thenReturn(Set.of("CLIENTE"));
        when(accounts.findById(memberId)).thenReturn(Optional.of(member));

        when(accounts.findByEmailIgnoreCase("admin@gymvip.pe")).thenReturn(Optional.of(
                new Account(UUID.randomUUID(), "admin@gymvip.pe", "hash", Set.of("ADMIN_EMPRESA"), "ACTIVO", false)));
        assertThrows(AccountNotFoundException.class, () -> service.getById(memberId, "admin@gymvip.pe"));
        assertThrows(AccountNotFoundException.class, () -> service.revokeSessions(memberId, "admin@gymvip.pe"));
        verify(sessions, never()).deleteByAccountId(any());
        verify(accounts, never()).save(any());
    }
}
