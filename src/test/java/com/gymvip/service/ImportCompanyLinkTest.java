package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import com.gymvip.repository.ImportCompanyLinkRepository;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ImportCompanyLinkTest {
    final UUID actor=UUID.randomUUID(), batch=UUID.randomUUID(), request=UUID.randomUUID(), org=UUID.randomUUID();
    final String email="operator@example.test";
    final CompanyOnboardingCommandService onboarding=mock(CompanyOnboardingCommandService.class);
    final ImportCompanyLinkRepository links=mock(ImportCompanyLinkRepository.class);
    final AuditService audit=mock(AuditService.class);
    final ImportCompanyLinkService service=new ImportCompanyLinkService(onboarding,links,audit);

    ImportCompanyLinkTest() {
        when(onboarding.authorizeImportLink(email,request)).thenReturn(
                new CompanyOnboardingCommandService.ApprovedCase(actor,"20131312955"," Contact@Example.Test ",org,false));
    }

    @Test void exactMatchLinksOneCaseAndReportsPendingActivation() {
        when(links.read(batch,"gym",true)).thenReturn(new ImportCompanyLinkRepository.Stage("20131312955","contact@example.test",null,false,true));
        var result=service.link(email,batch,"gym",request);
        assertEquals("WAITING_ACTIVATION",result.status());
        assertEquals(request,result.companyRequestId());
        verify(links).link(batch,"gym",request,actor);
        verify(audit).recordEvent(eq(email),eq("LINK_IMPORT_COMPANY"),eq("ImportBatch"),eq(batch.toString()),anyString());
    }

    @Test void replayDoesNotWriteAnotherEventOrChangeTheCase() {
        when(links.read(batch,"gym",true)).thenReturn(new ImportCompanyLinkRepository.Stage("20131312955","contact@example.test",request,false,true));
        assertEquals(request,service.link(email,batch,"gym",request).companyRequestId());
        verifyNoInteractions(audit);
        verify(links,never()).link(any(),anyString(),any(),any());
    }

    @Test void mismatchedContactRucExistingLinkOrActiveImportAreRejected() {
        for (var row : List.of(new ImportCompanyLinkRepository.Stage("20131312955","other@example.test",null,false,true),
                new ImportCompanyLinkRepository.Stage("20100047218","contact@example.test",null,false,true),
                new ImportCompanyLinkRepository.Stage("20131312955","contact@example.test",UUID.randomUUID(),false,true),
                new ImportCompanyLinkRepository.Stage("20131312955","contact@example.test",null,true,true))) {
            when(links.read(batch,"gym",true)).thenReturn(row);
            assertThrows(ConflictException.class,()->service.link(email,batch,"gym",request));
        }
        verifyNoInteractions(audit);
        verify(links,never()).link(any(),anyString(),any(),any());
    }
    @Test void readShowsTheStoredReceiptOrThePendingStateWithoutCreatingAnything() {
        when(links.read(batch,"gym",false)).thenReturn(
                new ImportCompanyLinkRepository.Stage("20131312955","contact@example.test",null,false,true),
                new ImportCompanyLinkRepository.Stage("20131312955","contact@example.test",null,false,false),
                new ImportCompanyLinkRepository.Stage("20131312955","contact@example.test",request,false,true));
        assertEquals("UNLINKED",service.detail(email,batch,"gym").status());
        assertEquals("LEGACY_RUC",service.detail(email,batch,"gym").status());
        assertEquals(request,service.detail(email,batch,"gym").companyRequestId());
        verify(onboarding,times(3)).authorizeImportOperator(email);
        verifyNoInteractions(audit);
    }
}
