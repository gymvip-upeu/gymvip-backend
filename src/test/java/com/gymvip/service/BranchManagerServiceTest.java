package com.gymvip.service;

import com.gymvip.dto.BranchManager.Candidate;
import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.repository.BranchManagerRepository;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BranchManagerServiceTest {
    final UUID company=UUID.randomUUID(), branch=UUID.randomUUID();
    final String email="admin@example.test";
    final Account actor=new Account(UUID.randomUUID(),email,"hash",Set.of("ADMIN"),"ACTIVO",false);
    final Candidate candidate=new Candidate(UUID.randomUUID(),"Ana","ana@example.test");
    final TenantScopeResolver scope=mock(TenantScopeResolver.class);
    final BranchManagerRepository rows=mock(BranchManagerRepository.class);
    final AuditService audit=mock(AuditService.class);
    final BranchManagerService service=new BranchManagerService(scope,rows,audit,mock(com.gymvip.repository.AccountRepository.class));

    BranchManagerServiceTest() {
        when(scope.resolveActorByEmail(email)).thenReturn(actor);
        when(scope.operationalScopeForActor(actor,company,branch)).thenReturn(new TenantScopeResolver.OperationalScope(company,branch));
        when(rows.candidates(company,branch)).thenReturn(List.of(candidate));
    }

    @Test void missingOrNoLongerEligibleResponsibleIsPending() {
        when(rows.branch(company,branch,false)).thenReturn(new BranchManagerRepository.Current(null,0),
                new BranchManagerRepository.Current(UUID.randomUUID(),1));
        assertEquals("PENDING",service.get(email,company,branch).status());
        assertNull(service.get(email,company,branch).manager());
    }

    @Test void assignsOnceAndReturnsUnchangedReceiptOnRetry() {
        when(rows.branch(company,branch,true)).thenReturn(new BranchManagerRepository.Current(null,0),
                new BranchManagerRepository.Current(candidate.accountId(),1));
        var first=service.assign(email,company,branch,candidate.accountId(),0);
        assertEquals("ASSIGNED",first.status());
        assertEquals(1,first.revision());
        assertEquals(first,service.assign(email,company,branch,candidate.accountId(),0));
        verify(rows).record(company,branch,null,candidate.accountId(),1,actor.getId());
        verify(audit).recordEvent(eq(email),eq("ASSIGN_BRANCH_MANAGER"),eq("Branch"),eq(branch.toString()),anyString());
    }

    @Test void rejectsStaleReplacementAndOutOfScopeCandidateBeforeWriting() {
        when(rows.branch(company,branch,true)).thenReturn(new BranchManagerRepository.Current(UUID.randomUUID(),2));
        assertThrows(ConflictException.class,()->service.assign(email,company,branch,candidate.accountId(),1));
        assertThrows(ConflictException.class,()->service.assign(email,company,branch,UUID.randomUUID(),2));
        verifyNoInteractions(audit);
    }

    @Test void branchManagerCannotDesignateThemselves() {
        actor.setRoles(Set.of("GERENTE_SEDE"));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                ()->service.assign(email,company,branch,candidate.accountId(),0));
        verifyNoInteractions(rows,audit);
    }
}
