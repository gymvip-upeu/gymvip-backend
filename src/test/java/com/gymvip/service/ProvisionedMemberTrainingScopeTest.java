package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.entity.*;
import com.gymvip.repository.*;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import java.time.Clock;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProvisionedMemberTrainingScopeTest {
    final UUID accountId=UUID.randomUUID(),client=UUID.randomUUID(),company=UUID.randomUUID(),branch=UUID.randomUUID();
    final String email="provisioned@example.test";
    final AccountRepository accounts=mock(AccountRepository.class);
    final BranchRepository branches=mock(BranchRepository.class);
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final MemberWorkspaceService members=mock(MemberWorkspaceService.class);
    final TenantScopeResolver scope=new TenantScopeResolver(accounts,branches);
    final Account actor=new Account(accountId,email,"unused",Set.of("CLIENTE"),"ACTIVO",false);
    final ClassReservationsService classes=new ClassReservationsService(jdbc,scope,members,mock(MembershipRepository.class),Clock.systemUTC());
    final ExerciseCatalogService exercises=new ExerciseCatalogService(jdbc,scope,members,new ObjectMapper(),mock(AuditService.class));
    final TrainingRepository training=new TrainingRepository(jdbc,accounts,members,scope);
    @BeforeEach void fixtures(){
        when(accounts.findByEmailIgnoreCase(email)).thenReturn(Optional.of(actor));
        when(accounts.findActiveRegisteredMemberBranches(accountId,email)).thenReturn(List.of(branch));
        var venue=new BranchEntity();venue.setId(branch);venue.setOrganizationId(company);venue.setStatus("ACTIVO");
        when(branches.findById(branch)).thenReturn(Optional.of(venue));
        when(members.ownClient(email)).thenReturn(client);when(members.findOwnClient(email)).thenReturn(Optional.of(client));when(members.registeredBranch(client)).thenReturn(branch);
    }
    @Test void memberProvisionedWithoutAccountTenantFieldsCanReadOwnClassesExercisesAndRoutines(){
        assertNull(actor.getOrganizationId());assertNull(actor.getPrimaryBranchId());
        assertDoesNotThrow(()->classes.list(email));assertDoesNotThrow(()->exercises.published(email,null,null));assertDoesNotThrow(()->training.listRoutinesForAccount(email));
        var reads=mockingDetails(jdbc).getInvocations().stream().filter(call->call.getMethod().getName().startsWith("query")).toList();
        assertEquals(3,reads.size());
        for(var read:reads){assertTrue(Arrays.asList(read.getArguments()).contains(company));assertTrue(Arrays.asList(read.getArguments()).contains(branch));}
    }
    @Test void memberCannotUseForeignCompanyOrBranchAndUnownedMemberRecordDoesNotGrantScope(){
        UUID foreign=UUID.randomUUID();
        assertThrows(AccessDeniedException.class,()->classes.list(email,foreign,branch));
        assertThrows(AccessDeniedException.class,()->exercises.published(email,null,null,company,foreign));
        assertThrows(AccessDeniedException.class,()->training.listRoutinesForAccount(email,foreign,null));
        when(members.registeredBranch(client)).thenReturn(foreign);
        assertThrows(AccessDeniedException.class,()->classes.list(email));
        assertThrows(AccessDeniedException.class,()->exercises.published(email,null,null));
        assertThrows(AccessDeniedException.class,()->training.listRoutinesForAccount(email));verifyNoInteractions(jdbc);
    }
    @Test void unassignedPlatformAccountUsesExplicitCompanyBeforeAnyImplicitTenantLookup(){
        actor.setRoles(Set.of("SUPER_ADMIN"));
        assertDoesNotThrow(()->classes.list(email,company,branch));
        assertDoesNotThrow(()->exercises.published(email,null,null,company,branch));
        assertDoesNotThrow(()->training.listRoutinesForAccount(email,company,branch));
        assertDoesNotThrow(()->training.createRoutine(email,"Rutina QA","Prueba","PRINCIPIANTE",30,false,null,"",List.of(),company,branch));
        verify(accounts,never()).findActiveRegisteredMemberBranches(accountId,email);
        assertThrows(IllegalArgumentException.class,()->classes.list(email,null,branch));
        assertThrows(IllegalArgumentException.class,()->exercises.published(email,null,null,null,branch));
        assertThrows(IllegalArgumentException.class,()->training.listRoutinesForAccount(email,null,branch));
    }
}
