package com.gymvip.controller;

import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.SessionRepository;
import com.gymvip.security.JwtService;
import com.gymvip.security.SecurityConfig;
import com.gymvip.security.TokenAuthenticationFilter;
import com.gymvip.service.SupplementPaymentLinkService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.UUID;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(MercadoPagoWebhookController.class)
@Import({SecurityConfig.class,TokenAuthenticationFilter.class})
class MercadoPagoWebhookSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean SupplementPaymentLinkService payments;
    @MockitoBean AccountRepository accounts;
    @MockitoBean SessionRepository sessions;
    @MockitoBean JwtService jwt;
    final UUID organization=UUID.randomUUID();
    final String order="ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9";
    String endpoint(){return "/api/v1/payments/mercadopago/"+organization+"/webhook";}

    @Test void providerCallbackCanReachSignatureVerificationWithoutAnApplicationJwt() throws Exception {
        mvc.perform(post(endpoint()).queryParam("data.id",order)
            .header("x-request-id","provider-request").header("x-signature","signature-fixture")
            .contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"order\",\"live_mode\":false,\"data\":{\"id\":\""+order+"\"}}"))
            .andExpect(status().isOk());
        verify(payments).processMercadoPagoEvent(eq(organization),eq(order),eq("provider-request"),eq("signature-fixture"),any());
    }

    @Test void invalidProviderSignatureStillFailsClosed() throws Exception {
        doThrow(new AccessDeniedException("Firma invalida")).when(payments).processMercadoPagoEvent(any(),any(),any(),any(),any());
        mvc.perform(post(endpoint()).queryParam("data.id",order).header("x-request-id","bad").header("x-signature","bad")
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
    }

    @Test void callbackExceptionDoesNotExposeOtherPaymentPathsOrMethods() throws Exception {
        mvc.perform(get(endpoint())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/payments/mercadopago/"+organization+"/refund").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isUnauthorized());
        verifyNoInteractions(payments);
    }
}
