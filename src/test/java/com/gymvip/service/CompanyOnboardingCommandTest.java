package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.CompanyOnboarding.Approval;
import com.gymvip.entity.Account;
import com.gymvip.exception.CompanyOnboardingException;
import com.gymvip.integration.ApiPeruDevRucClient.Lookup;
import com.gymvip.repository.CompanyOnboardingRepository;
import com.gymvip.repository.SaasPlatformRepository;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CompanyOnboardingCommandTest {
    private final String email="operator@example.test";
    private final String ruc="20131312955";
    private final UUID actor=UUID.randomUUID(), id=UUID.randomUUID(), key=UUID.randomUUID();
    private final Instant now=Instant.parse("2026-12-01T12:00:00Z");
    private final CompanyOnboardingRepository rows=mock(CompanyOnboardingRepository.class);
    private final SaasPlatformRepository platform=mock(SaasPlatformRepository.class);
    private final CompanyInvitationService invitations=mock(CompanyInvitationService.class);
    private final CompanyRucLookupService lookup=mock(CompanyRucLookupService.class);
    private final CompanyOnboardingCommandService service;

    CompanyOnboardingCommandTest() {
        var scope=mock(TenantScopeResolver.class);
        when(scope.resolveActorByEmail(email)).thenReturn(new Account(actor,email,"hash",Set.of("SUPER_ADMIN"),"ACTIVO",false));
        var pending=new CompanyOnboardingRepository.RequestState(ruc,null,"RECIBIDA",true);
        when(rows.request(id,false)).thenReturn(pending);
        when(rows.request(id,true)).thenReturn(pending);
        service=new CompanyOnboardingCommandService(scope,rows,platform,invitations,lookup,new ObjectMapper(),
                mock(PlatformTransactionManager.class),Clock.fixed(now,ZoneOffset.UTC));
    }

    @Test void requiresOperatorAuthorizationBeforeLookingUp() {
        var failure=assertThrows(CompanyOnboardingException.class,()->service.approve(email,id,true,new Approval(key,false)));
        assertEquals("CONTACT_AUTHORIZATION_REQUIRED",failure.code());
        verifyNoInteractions(lookup,platform,invitations);
    }

    @Test void providerFailureCannotBecomeFiscalApproval() {
        when(lookup.lookup(ruc)).thenReturn(new Lookup(false,"PROVIDER_UNAVAILABLE",true,"Temporalmente no disponible",
                ruc,null,null,null,null,now));
        var failure=assertThrows(CompanyOnboardingException.class,()->service.approve(email,id,true,new Approval(key,true)));
        assertEquals("PROVIDER_UNAVAILABLE",failure.code());
        verifyNoInteractions(platform,invitations);
    }

    @Test void inactiveOrExpiredProofCannotCreateAnOrganization() {
        when(lookup.lookup(ruc)).thenReturn(new Lookup(true,"FOUND",false,"Resultado",ruc,"Registro","INACTIVO","HABIDO",null,now));
        assertEquals("FISCAL_NOT_ELIGIBLE",assertThrows(CompanyOnboardingException.class,
                ()->service.approve(email,id,true,new Approval(key,true))).code());
        when(lookup.lookup(ruc)).thenReturn(new Lookup(true,"FOUND",false,"Resultado",ruc,"Registro","ACTIVO","HABIDO",
                null,now.minus(Duration.ofHours(24))));
        assertEquals("FISCAL_NOT_ELIGIBLE",assertThrows(CompanyOnboardingException.class,
                ()->service.approve(email,id,true,new Approval(key,true))).code());
        verifyNoInteractions(platform,invitations);
    }

    @Test void sameCommandReplaysWithoutLookupOrDeliveryAndDifferentDestinationConflicts() {
        var proof=new Lookup(true,"FOUND",false,"Resultado",ruc,"Nombre fiscal completo","ACTIVO","HABIDO",null,now);
        when(lookup.lookup(ruc)).thenReturn(proof);
        when(rows.result(id)).thenReturn(Map.of("requestId",id,"organizationId",UUID.randomUUID()));
        var initial=service.approve(email,id,true,new Approval(key,true));
        assertTrue(initial.created());
        var digest=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(rows).saveCommand(eq(actor),eq("APPROVE"),eq(key),digest.capture(),eq(id));
        when(rows.previous(actor,"APPROVE",key)).thenReturn(Optional.of(new CompanyOnboardingRepository.Command(digest.getValue(),id)));
        var repeat=service.approve(email,id,true,new Approval(key,true));
        assertFalse(repeat.created());
        assertEquals(initial.body(),repeat.body());
        assertEquals("COMMAND_PAYLOAD_CONFLICT",assertThrows(CompanyOnboardingException.class,
                ()->service.approve(email,UUID.randomUUID(),true,new Approval(key,true))).code());
        verify(lookup).lookup(ruc);
        verify(platform).provisionAuthorizedRequest(id,email,true);
        verify(invitations).send(id,email,false);
    }
}
