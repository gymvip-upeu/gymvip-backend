package com.gymvip.service;

import com.gymvip.features.privacy.application.PrivacyRequestService;
import com.gymvip.exception.ConflictException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** PostgreSQL/Flyway in CI only; no email, WhatsApp or account mutation. */
@SpringBootTest @AutoConfigureMockMvc @Transactional
class PrivacyRequestsIntegrationTest {
    @Autowired PrivacyRequestService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Test void receiptIsDurableIdempotentAndDoesNotEnumerateOrDeleteAccounts() {
        UUID request=UUID.randomUUID();
        long accounts=jdbc.queryForObject("SELECT COUNT(*) FROM accounts",Long.class);
        var receipt=service.submit(request,"Solicitante Prueba","NO-ACCOUNT@example.test","Solicitud de revisión");
        assertEquals(receipt,service.submit(request,"Solicitante Prueba","no-account@example.test","Solicitud de revisión"));
        assertThrows(ConflictException.class,()->service.submit(request,"Otra Persona","no-account@example.test","Solicitud de revisión"));
        assertEquals("RECEIVED",receipt.status());
        assertTrue(service.status(receipt.trackingCode(),"different@example.test").isEmpty());
        assertEquals(accounts,jdbc.queryForObject("SELECT COUNT(*) FROM accounts",Long.class));
    }
    @Test void reviewRequiresIdentityAndResponseEvidenceAndRejectsStaleVersions() {
        var receipt=service.submit(UUID.randomUUID(),"Solicitante Prueba","case@example.test","");
        UUID id=jdbc.queryForObject("SELECT id FROM privacy_requests WHERE tracking_code=?",UUID.class,receipt.trackingCode());
        assertThrows(IllegalArgumentException.class,()->service.review(id,0,"UNDER_REVIEW","","","operator@example.test"));
        service.review(id,0,"IDENTITY_PENDING","","","operator@example.test");
        assertThrows(ConflictException.class,()->service.review(id,0,"UNDER_REVIEW","verification-1","","operator@example.test"));
        service.review(id,1,"UNDER_REVIEW","verification-1","","operator@example.test");
        service.review(id,2,"ANSWERED","verification-1","response-1","operator@example.test");
        assertEquals("ANSWERED",service.status(receipt.trackingCode(),"case@example.test").orElseThrow().status());
        assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM privacy_request_events WHERE request_id=?",Integer.class,id));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM privacy_request_events WHERE request_id=? AND next_status='ANSWERED' AND verification_reference='verification-1' AND response_reference='response-1'",Integer.class,id));
        assertTrue(service.list("ANSWERED",0,20).stream().anyMatch(c->c.id().equals(id)));
    }
    @Test void anonymousIntakeWorksButQueueIsPrivate() throws Exception {
        mvc.perform(post("/api/v1/public/privacy-requests").contentType("application/json").content("{\"requestId\":\""+UUID.randomUUID()+"\",\"fullName\":\"Persona Prueba\",\"email\":\"privacy@example.test\",\"consent\":true}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("RECEIVED"));
        mvc.perform(get("/api/v1/platform/privacy-requests")).andExpect(status().isUnauthorized());
    }
    @Test @WithMockUser(roles="ADMIN_EMPRESA") void businessAdminCannotReadPlatformPrivacyCases() throws Exception {
        mvc.perform(get("/api/v1/platform/privacy-requests")).andExpect(status().isForbidden());
    }
    @Test @WithMockUser(roles="SUPER_ADMIN") void platformCanReadQueue() throws Exception {
        mvc.perform(get("/api/v1/platform/privacy-requests")).andExpect(status().isOk());
    }
}
