package com.gymvip.integration;

import com.gymvip.integration.ApiPeruDevRucClient;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class ApiPeruDevRucClientTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-29T05:00:00Z"), ZoneOffset.UTC);

    @Test
    void rejectsInvalidRucWithoutCallingProvider() {
        var builder = RestClient.builder().baseUrl("https://api.apiperu.dev");
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new ApiPeruDevRucClient(builder.build(), CLOCK, "qa-only-token", true);
        assertTrue(ApiPeruDevRucClient.validRuc("20131312955"));
        assertTrue(ApiPeruDevRucClient.validRuc("20100047218"));
        assertFalse(ApiPeruDevRucClient.validRuc("20131312954"));
        assertFalse(ApiPeruDevRucClient.validRuc("00000000000"));
        var result = client.lookup("20131312954");
        assertEquals("INVALID_RUC", result.code());
        assertEquals(HttpStatus.BAD_REQUEST, ApiPeruDevRucClient.status(result));
        server.verify();
    }

    @Test
    void validatesDocumentAndUsesServerCredential() {
        var builder = RestClient.builder().baseUrl("https://api.apiperu.dev");
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.apiperu.dev/ruc"))
                .andExpect(method(HttpMethod.POST)).andExpect(header("Authorization", "Bearer qa-only-token"))
                .andExpect(content().json("{\"ruc\":\"20131312955\"}"))
                .andRespond(withSuccess("""
                        {"success":true,"data":{"ruc":"20131312955","nombre_o_razon_social":"Empresa de prueba",
                        "estado":"ACTIVO","condicion":"HABIDO","direccion":"Lima"}}
                        """, MediaType.APPLICATION_JSON));
        var result = new ApiPeruDevRucClient(builder.build(), CLOCK, "qa-only-token", true).lookup("20131312955");
        assertTrue(result.success());
        assertEquals("Empresa de prueba", result.businessName());
        assertEquals(CLOCK.instant(), result.checkedAt());
        server.verify();
    }

    @Test
    void quotaFailureReturnsSafeRetryableResult() {
        var builder = RestClient.builder().baseUrl("https://api.apiperu.dev");
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.apiperu.dev/ruc")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                .contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"private-provider-detail\"}"));
        var result = new ApiPeruDevRucClient(builder.build(), CLOCK, "qa-only-token", true).lookup("20131312955");
        assertFalse(result.success());
        assertTrue(result.retryable());
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ApiPeruDevRucClient.status(result));
        assertFalse(result.message().contains("private-provider-detail"));
        server.verify();
    }

    @Test
    void missingCredentialAndMismatchedDocumentDoNotVerifyCompany() {
        var builder = RestClient.builder().baseUrl("https://api.apiperu.dev");
        var server = MockRestServiceServer.bindTo(builder).build();
        var missing = new ApiPeruDevRucClient(builder.build(), CLOCK, "", true).lookup("20131312955");
        assertEquals("PROVIDER_NOT_CONFIGURED", missing.code());
        server.verify();

        var otherBuilder = RestClient.builder().baseUrl("https://api.apiperu.dev");
        var otherServer = MockRestServiceServer.bindTo(otherBuilder).build();
        otherServer.expect(requestTo("https://api.apiperu.dev/ruc")).andRespond(withSuccess("""
                {"success":true,"data":{"ruc":"20100047218","nombre_o_razon_social":"Otra empresa",
                "estado":"ACTIVO","condicion":"HABIDO"}}
                """, MediaType.APPLICATION_JSON));
        var result = new ApiPeruDevRucClient(otherBuilder.build(), CLOCK, "qa-only-token", true).lookup("20131312955");
        assertFalse(result.success());
        assertEquals("PROVIDER_INVALID_RESPONSE", result.code());
        assertNull(result.businessName());
        otherServer.verify();
    }
}
