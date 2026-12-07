package com.gymvip.service;

import com.gymvip.dto.MembershipTransfer.*;
import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.repository.MembershipTransferRepository;
import com.gymvip.repository.MembershipTransferRepository.Context;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.access.AccessDeniedException;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MembershipTransferServiceTest {
    MembershipTransferRepository rows=mock(MembershipTransferRepository.class);
    TenantScopeResolver scopes=mock(TenantScopeResolver.class);
    AuditService audit=mock(AuditService.class);
    UUID account=UUID.randomUUID(),client=UUID.randomUUID(),membership=UUID.randomUUID(),org=UUID.randomUUID(),origin=UUID.randomUUID(),destination=UUID.randomUUID(),plan=UUID.randomUUID();
    String email="transfer@example.test";
    MembershipTransferService service=new MembershipTransferService(rows,scopes,audit);
    Account actor;
    Context context;
    @BeforeEach void fixture(){
        actor=new Account(account,email,"unused",Set.of("CLIENTE"),"ACTIVO",false);
        when(scopes.resolveActorByEmail(email)).thenReturn(actor);
        context=new Context(membership,client,account,org,origin,plan,true,"ELIGIBLE");
        when(rows.ownContext(account,false)).thenReturn(context);
        when(rows.ownContext(account,true)).thenReturn(context);
        when(rows.destinations(org,origin)).thenReturn(List.of(new Destination(destination,"Destino")));
        when(rows.pending(client)).thenReturn(null);
        when(rows.byRequest(any(),any())).thenReturn(Optional.empty());
    }
    Transfer transfer(String status){return new Transfer(UUID.randomUUID(),UUID.randomUUID(),membership,org,origin,destination,status,"Cambio solicitado",null,Instant.now(),null);}
    @Test void eligibilityDoesNotChangeCoverageOrVenue(){
        assertTrue(service.eligibility(email).eligible());
        verify(rows,never()).apply(any(),any());
        verify(rows,never()).insert(any(),any(),any());
    }
    @Test void policyDisabledPreventsSubmission(){
        when(rows.ownContext(account,true)).thenReturn(new Context(membership,client,account,org,origin,plan,false,"PLAN_POLICY_DISABLED"));
        assertThrows(ConflictException.class,()->service.submit(email,new Create(UUID.randomUUID(),membership,destination,"Cambio solicitado")));
        verify(rows,never()).insert(any(),any(),any());
    }
    @Test void requestReplayReturnsSameTransferWithoutInsert(){
        Transfer saved=transfer("APROBADA");
        when(rows.byRequest(account,saved.requestId())).thenReturn(Optional.of(saved));
        assertEquals(saved,service.submit(email,new Create(saved.requestId(),membership,destination,saved.reason())));
        verify(rows,never()).insert(any(),any(),any());
    }
    @Test void requestReplayRejectsChangedDestinationAndReason(){
        Transfer saved=transfer("PENDIENTE");when(rows.byRequest(account,saved.requestId())).thenReturn(Optional.of(saved));
        assertThrows(ConflictException.class,()->service.submit(email,new Create(saved.requestId(),membership,UUID.randomUUID(),saved.reason())));
        assertThrows(ConflictException.class,()->service.submit(email,new Create(saved.requestId(),membership,destination,"Otro motivo")));
    }
    @Test void pendingRequestCannotBeDuplicated(){
        when(rows.pending(client)).thenReturn(UUID.randomUUID());
        assertThrows(ConflictException.class,()->service.submit(email,new Create(UUID.randomUUID(),membership,destination,"Cambio solicitado")));
    }
    @Test void foreignOrInactiveDestinationIsRejected(){
        assertThrows(ConflictException.class,()->service.submit(email,new Create(UUID.randomUUID(),membership,UUID.randomUUID(),"Cambio solicitado")));
    }
    void manager(String role){actor.setRoles(Set.of(role));when(scopes.operationalScopeForActor(actor,org,null)).thenReturn(new TenantScopeResolver.OperationalScope(org,null));}
    @Test void reviewerRevalidatesBeforeApplyingAndLeavesPendingWhenPolicyChanged(){
        manager("ADMIN_EMPRESA");Transfer saved=transfer("PENDIENTE");
        when(rows.lockTransfer(saved.id())).thenReturn(saved);when(rows.contextForTransfer(saved.id())).thenReturn(new Context(membership,client,account,org,origin,plan,false,"MEMBERSHIP_NOT_CURRENT"));
        assertThrows(ConflictException.class,()->service.decide(email,org,null,saved.id(),new Decision("APROBADA","Verificado")));
        verify(rows,never()).apply(any(),any());verify(rows,never()).finish(any(),any(),any(),any());
    }
    @ParameterizedTest @ValueSource(strings={"AUDITOR_EMPRESA","AUDITOR","RECEPCION","CAJERO","CONTADOR","ENTRENADOR","SOPORTE_PLATAFORMA","CLIENTE"})
    void nonDecisionRolesCannotDecide(String role){manager(role);assertThrows(AccessDeniedException.class,()->service.decide(email,org,null,UUID.randomUUID(),new Decision("APROBADA","Verificado")));}
    @ParameterizedTest @ValueSource(strings={"GERENTE","ADMIN","GERENTE_GENERAL","ADMIN_EMPRESA","SUPER_ADMIN"})
    void canonicalManagersAndLegacyAliasesCanDecide(String role){
        manager(role);Transfer saved=transfer("PENDIENTE");
        when(rows.lockTransfer(saved.id())).thenReturn(saved);when(rows.contextForTransfer(saved.id())).thenReturn(context);
        when(rows.get(saved.id())).thenReturn(saved);
        service.decide(email,org,null,saved.id(),new Decision("APROBADA","Verificado"));
        verify(rows).apply(context,destination);verify(rows).finish(saved.id(),"APROBADA","Verificado",account);verify(rows).notifyParticipants(saved.id(),"APROBADA");
    }
    @Test void originManagerCannotUseAnotherBranchScope(){
        manager("GERENTE_SEDE");Transfer saved=transfer("PENDIENTE");UUID other=UUID.randomUUID();
        when(scopes.operationalScopeForActor(actor,org,other)).thenReturn(new TenantScopeResolver.OperationalScope(org,other));
        when(rows.lockTransfer(saved.id())).thenReturn(saved);
        assertThrows(AccessDeniedException.class,()->service.decide(email,org,other,saved.id(),new Decision("RECHAZADA","Verificado")));
    }
    @Test void cancellationOnlyForPendingOwnedRequest(){
        Transfer saved=transfer("APROBADA");when(rows.lockOwnedTransfer(account,saved.id())).thenReturn(saved);
        assertThrows(ConflictException.class,()->service.cancel(email,saved.id()));verify(rows,never()).finish(any(),any(),any(),any());
    }
}
