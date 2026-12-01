package com.gymvip.service;

import com.gymvip.integration.CommsServiceClient;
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
    @Test void intermediaryChallengeDoesNotMasqueradeAsBadServiceCredentials() {
        server.expect(requestTo("http://comms.test/api/v1/messages/email"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).body("<html>private relay challenge</html>").contentType(MediaType.TEXT_HTML));
        var result=send();
        assertFalse(result.dispatched());
        assertEquals("UPSTREAM_ACCESS_BLOCKED",result.status());
        assertFalse(result.errorMessage().contains("private relay challenge"));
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
    @Test void unknownRelayOutcomeIsSanitizedAndDistinguishedFromRejection() {
        server.expect(requestTo("http://comms.test/api/v1/messages/email")).andRespond(
                withStatus(HttpStatus.BAD_GATEWAY).contentType(MediaType.APPLICATION_JSON)
                .body("{\"status\":\"DESCONOCIDO\",\"message\":\"private-provider-body\"}"));
        var result=send();
        assertFalse(result.dispatched());
        assertEquals("DESCONOCIDO",result.status());
        assertFalse(result.errorMessage().contains("private-provider-body"));
        server.verify();
    }
    private CommsServiceClient.CommsDispatchResult send() {
        return client.sendAccountSecurityEmail("destination@example.test","Test","account_email_change",Map.of("code","123456"));
    }
}
