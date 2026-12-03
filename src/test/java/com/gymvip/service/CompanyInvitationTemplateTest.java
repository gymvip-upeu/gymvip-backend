package com.gymvip.service;

import com.gymvip.exception.CompanyOnboardingException;
import com.gymvip.exception.ConflictException;
import com.gymvip.repository.CompanyInvitationRepository;
import com.gymvip.service.MemberAccessService.SecurityEmail;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CompanyInvitationTemplateTest {
    final CompanyInvitationRepository repository = mock(CompanyInvitationRepository.class);
    final PasswordEncoder encoder = mock(PasswordEncoder.class);
    final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    final AuditService audit = mock(AuditService.class);
    final UUID request = UUID.randomUUID();
    final UUID account = UUID.randomUUID();
    final String actor = "operator@example.test";
    final String email = "contact@example.test";
    final CompanyInvitationService service = new CompanyInvitationService(repository, encoder, events, audit,
            "https://portal.example.test/activar-empresa");

    @Test void onlyLinkIsSentAndOnlyDigestIsPersisted() throws Exception {
        when(repository.pending(request)).thenReturn(Optional.of(new CompanyInvitationRepository.Pending(account,email,null,false)));
        assertEquals("PENDING",service.send(request,actor,false));
        var mail = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(mail.capture());
        SecurityEmail sent=(SecurityEmail)mail.getValue();
        assertEquals("company_activation",sent.template());
        assertEquals(Set.of("link","idempotencyKey"),sent.variables().keySet());
        String link=(String)sent.variables().get("link");
        assertTrue(link.matches("https://portal[.]example[.]test/activar-empresa#token=[0-9a-f]{64}"));
        String token=link.substring(link.indexOf('#')+7);
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
        verify(repository).issue(sent.invitationId(),request,account,hash,actor,"PENDING");
        verifyNoInteractions(encoder);
    }

    @Test void missingPortalStillRecordsFailedDeliveryAndDoesNotSend() {
        when(repository.pending(request)).thenReturn(Optional.of(new CompanyInvitationRepository.Pending(account,email,null,false)));
        var unconfigured = new CompanyInvitationService(repository,encoder,events,audit,"");
        assertEquals("FAILED",unconfigured.send(request,actor,false));
        verify(repository).issue(any(),eq(request),eq(account),anyString(),eq(actor),eq("FAILED"));
        verifyNoInteractions(events,encoder);
    }

    @Test void completedOrSuspendedAccountCannotReceiveAnotherInvitation() {
        when(repository.pending(request)).thenReturn(Optional.empty());
        assertThrows(ConflictException.class,()->service.send(request,actor,true));
        verifyNoInteractions(events,encoder);
    }

    @Test void retryKeepsPreviousFailedInvitationUntilExplicitResend() {
        when(repository.pending(request)).thenReturn(Optional.of(new CompanyInvitationRepository.Pending(account,email,"FAILED",false)));
        assertEquals("FAILED",service.send(request,actor,false));
        verifyNoInteractions(events,encoder);
    }

    @Test void directConsentAndVersionAreRequiredBeforePasswordOrAccountChanges() {
        var row = new CompanyInvitationRepository.Activation(request,account,UUID.randomUUID(),email,true);
        when(repository.activation(anyString())).thenReturn(Optional.of(row));
        String token="b".repeat(64);
        String password="ActivacionQA123!";
        assertEquals("LEGAL_ACCEPTANCE_REQUIRED",assertThrows(CompanyOnboardingException.class,
                ()->service.activate(token,password,false,null)).code());
        assertEquals("LEGAL_VERSION_OUTDATED",assertThrows(CompanyOnboardingException.class,
                ()->service.activate(token,password,true,"old")).code());
        verifyNoInteractions(encoder);
        when(repository.currentTerms("current")).thenReturn(true);
        when(encoder.encode(password)).thenReturn("encoded");
        service.activate(token,password,true,"current");
        verify(repository).activate(row,"encoded","current");
    }
}
