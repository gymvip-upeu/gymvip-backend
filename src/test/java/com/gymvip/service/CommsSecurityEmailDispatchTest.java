package com.gymvip.service;

import com.gymvip.features.communications.application.CommsServiceClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class CommsSecurityEmailDispatchTest {
    MockRestServiceServer server;
    CommsServiceClient client;
    @BeforeEach void setup() {
        var builder=RestClient.builder().baseUrl("http://comms.test");
        server=MockRestServiceServer.bindTo(builder).build();
        client=new CommsServiceClient("http://comms.test","test-only-key");
        ReflectionTestUtils.setField(client,"restClient",builder.build());
    }
    @Test void serviceAuthenticationFailureHasSafeActionableDiagnostic() {
        server.expect(requestTo("http://comms.test/api/v1/messages/email"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("private-code-and-address").contentType(MediaType.TEXT_PLAIN));
        var result=send();
        assertFalse(result.dispatched());
        assertEquals("SERVICE_AUTHENTICATION_FAILED",result.status());
        assertTrue(result.errorMessage().contains("HTTP 401"));
        assertFalse(result.errorMessage().contains("private-code-and-address"));
        server.verify();
    }
    @Test void simulatedAcceptanceCannotAuthorizeEmailChange() {
        server.expect(requestTo("http://comms.test/api/v1/messages/email"))
                .andRespond(withSuccess("{\"status\":\"ACEPTADO_PROVEEDOR\",\"deliveryId\":\"sim_mail_test\"}",MediaType.APPLICATION_JSON));
        assertFalse(send().dispatched());
        server.verify();
    }
    @Test void realAcceptanceDoesNotClaimDeliveryToInbox() {
        server.expect(requestTo("http://comms.test/api/v1/messages/email"))
                .andRespond(withSuccess("{\"status\":\"ACEPTADO_PROVEEDOR\",\"deliveryId\":\"provider-test\"}",MediaType.APPLICATION_JSON));
        var result=send();
        assertTrue(result.dispatched());
        assertEquals("ACEPTADO_PROVEEDOR",result.status());
        server.verify();
    }
    private CommsServiceClient.CommsDispatchResult send() {
        return client.sendAccountSecurityEmail("destination@example.test","Test","account_email_change",Map.of("code","123456"));
    }
}
