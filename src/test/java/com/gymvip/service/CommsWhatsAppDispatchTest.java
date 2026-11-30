package com.gymvip.service;

import com.gymvip.features.communications.application.CommsServiceClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class CommsWhatsAppDispatchTest {
    private MockRestServiceServer server;
    private CommsServiceClient client;

    @BeforeEach
    void setUp() {
        var builder = RestClient.builder().baseUrl("http://comms.test");
        server = MockRestServiceServer.bindTo(builder).build();
        client = new CommsServiceClient("http://comms.test", "test-service-key");
        ReflectionTestUtils.setField(client, "restClient", builder.build());
    }

    private CommsServiceClient.CommsDispatchResult dispatch(String response) {
        server.expect(requestTo("http://comms.test/api/v1/messages/whatsapp"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        var result = client.sendWhatsAppReminder("test-request", "+51999888777", "reminder",
                List.of("Socio"), true, null, "Socio", null);
        server.verify();
        return result;
    }

    @Test
    void httpSuccessDoesNotHideFailedDispatchOrProviderError() {
        var result = dispatch("""
                {"status":"FALLIDO","externalMessageId":null,"errorMessage":"Plantilla rechazada"}
                """);
        assertFalse(result.dispatched());
        assertNull(result.deliveryId());
        assertEquals("FALLIDO", result.status());
        assertEquals("Plantilla rechazada", result.errorMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACEPTADO_PROVEEDOR", "ENVIADO", "ENTREGADO", "LEIDO"})
    void preservesAcceptedAndDeliveryStatesWithoutPromotingThem(String status) {
        var result = dispatch("{\"status\":\"" + status + "\",\"externalMessageId\":\"wamid.test\",\"errorMessage\":null}");
        assertTrue(result.dispatched());
        assertEquals("wamid.test", result.deliveryId());
        assertEquals(status, result.status());
        assertNull(result.errorMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"SOLICITADO", "DESCONOCIDO", "UNEXPECTED", ""})
    void unconfirmedStateIsNotADispatch(String status) {
        var result = dispatch("{\"status\":\"" + status + "\",\"externalMessageId\":null}");
        assertFalse(result.dispatched());
        assertNull(result.deliveryId());
        assertNotNull(result.errorMessage());
    }

    @Test
    void acceptedWithoutProviderIdentifierIsNotConfirmed() {
        var result = dispatch("{\"status\":\"ACEPTADO_PROVEEDOR\",\"externalMessageId\":null}");
        assertFalse(result.dispatched());
        assertNull(result.deliveryId());
        assertEquals("ACEPTADO_PROVEEDOR", result.status());
    }

    @Test
    void missingStatusAndIdentifierRemainUnconfirmed() {
        var result = dispatch("{}");
        assertFalse(result.dispatched());
        assertNull(result.deliveryId());
        assertEquals("DESCONOCIDO", result.status());
        assertNotNull(result.errorMessage());
    }
}
