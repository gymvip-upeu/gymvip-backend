package com.gymvip.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IntegrationDiagnosticsServiceTest {
    private final ObjectMapper mapper=new ObjectMapper().findAndRegisterModules();
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private static class Time extends Clock {
        Instant now=Instant.parse("2026-12-01T17:00:00Z");
        public ZoneId getZone(){return ZoneOffset.UTC;}
        public Clock withZone(ZoneId zone){return this;}
        public Instant instant(){return now;}
    }
    private Object service(MockEnvironment env,Clock clock) throws Exception {
        ResourceLoader loader=mock(ResourceLoader.class);
        when(loader.getResource(anyString())).thenReturn(new ByteArrayResource("{\"observedAt\":\"2026-12-01T16:21:32Z\",\"expiresAt\":\"2026-12-02T16:21:32Z\",\"source\":\"ARM_AUTHORIZED_READ_ONLY\",\"resourceCount\":9,\"apps\":2}".getBytes(StandardCharsets.UTF_8)));
        Class<?> contract=assertDoesNotThrow(()->Class.forName("com.gymvip.service.IntegrationDiagnosticsService"),
                "Falta el contrato de diagnóstico pasivo separado de las comprobaciones activas");
        return contract
                .getConstructor(Environment.class,JdbcTemplate.class,ObjectMapper.class,ResourceLoader.class,Clock.class)
                .newInstance(env,jdbc,mapper,loader,clock);
    }
    private JsonNode invoke(Object target,String method,Object... args) throws Exception {
        var result=args.length==0?target.getClass().getMethod(method).invoke(target)
                :target.getClass().getMethod(method,String.class).invoke(target,args);
        return mapper.valueToTree(result);
    }
    private JsonNode provider(JsonNode snapshot,String id){
        for(JsonNode item:snapshot.get("providers"))if(item.path("id").asText().equals(id))return item;
        throw new AssertionError("Missing provider "+id);
    }
    private void close(Object service) throws Exception {((AutoCloseable)service).close();}

    @Test void passiveSnapshotNeverUsesDatabaseOrRevealsConfiguredSecrets() throws Exception {
        var env=new MockEnvironment().withProperty("RENDER","true").withProperty("RENDER_GIT_COMMIT","a".repeat(40))
                .withProperty("CULQI_SECRET_KEY","sk_test_never-output-this")
                .withProperty("FIREBASE_SERVICE_ACCOUNT_BASE64","private-firebase-value")
                .withProperty("app.comms.token","private-service-key");
        Object target=service(env,new Time());
        try {
            JsonNode view=invoke(target,"snapshot");
            assertEquals(10,view.path("providers").size());
            assertEquals("RENDER",view.path("environment").path("platform").asText());
            assertEquals("SANDBOX",provider(view,"culqi").path("state").asText());
            assertEquals("APROVISIONADO",provider(view,"azure").path("state").asText());
            assertEquals("NO_VERIFICADO",provider(view,"azure").path("availability").asText());
            for(String secret:new String[]{"sk_test_never-output-this","private-firebase-value","private-service-key"})assertFalse(view.toString().contains(secret));
            verifyNoInteractions(jdbc);
        } finally {close(target);}
    }

    @Test void activeBridgeChecksAuthenticationButNeverClaimsProviderDelivery() throws Exception {
        var calls=new AtomicInteger();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/v1/channels/status",exchange->{
            calls.incrementAndGet();
            boolean authorized="test-service-key".equals(exchange.getRequestHeaders().getFirst("X-Service-Key"));
            byte[] body=(authorized?"{\"channels\":{\"email\":{\"enabled\":true,\"status\":\"CONFIGURED_REAL\",\"configurationComplete\":true},\"whatsapp\":{\"enabled\":true,\"status\":\"SIMULATION\",\"configurationComplete\":true}}}":"{}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(authorized?200:401,body.length);exchange.getResponseBody().write(body);exchange.close();
        });
        server.start();
        var time=new Time();
        var env=new MockEnvironment().withProperty("app.comms.url","http://127.0.0.1:"+server.getAddress().getPort())
                .withProperty("app.comms.token","test-service-key");
        Object target=service(env,time);
        try {
            assertEquals(0,calls.get());invoke(target,"snapshot");assertEquals(0,calls.get());
            JsonNode view=invoke(target,"check","comms");
            assertEquals(2,calls.get());
            assertEquals("OPERATIVO",provider(view,"comms").path("state").asText());
            assertEquals("VERIFICADO",provider(view,"comms").path("authentication").asText());
            assertEquals("CONFIGURADO",provider(view,"email").path("state").asText());
            assertEquals("NO_VERIFICADO",provider(view,"email").path("authentication").asText());
            assertTrue(provider(view,"email").path("lastSuccessfulAt").isNull());
            assertEquals("SIMULACION",provider(view,"whatsapp").path("state").asText());
            invoke(target,"snapshot");assertEquals(2,calls.get());
            var denied=assertThrows(java.lang.reflect.InvocationTargetException.class,()->invoke(target,"check","email"));
            assertInstanceOf(com.gymvip.exception.TooManyRequestsException.class,denied.getCause());
            assertEquals(2,calls.get());
            time.now=time.now.plusSeconds(301);
            JsonNode stale=provider(invoke(target,"snapshot"),"comms");
            assertEquals("NO_VERIFICADO",stale.path("state").asText());
            assertFalse(stale.path("lastSuccessfulAt").isNull());
            assertEquals(2,calls.get());
        } finally {close(target);server.stop(0);}
    }

    @Test void oldInfrastructureEvidenceExpiresWithoutPretendingResourcesWereNeverProvisioned() throws Exception {
        Time time=new Time();time.now=Instant.parse("2026-12-03T17:00:00Z");
        Object target=service(new MockEnvironment(),time);
        try {
            JsonNode azure=provider(invoke(target,"snapshot"),"azure");
            assertEquals("NO_VERIFICABLE",azure.path("state").asText());
            assertTrue(azure.path("configured").asBoolean());
            assertTrue(azure.path("evidence").toString().contains("APROVISIONADO"));
        } finally {close(target);}
    }

    private JsonNode bridgeResponse(int httpCode,String contentType,String body,boolean requireKey) throws Exception {
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/v1/channels/status",exchange->{
            boolean authorized="test-service-key".equals(exchange.getRequestHeaders().getFirst("X-Service-Key"));
            byte[] content=body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type",contentType);
            exchange.sendResponseHeaders(requireKey&&!authorized?401:httpCode,content.length);
            exchange.getResponseBody().write(content);exchange.close();
        });server.start();
        Object target=service(new MockEnvironment().withProperty("app.comms.url","http://127.0.0.1:"+server.getAddress().getPort())
                .withProperty("app.comms.token","test-service-key"),new Time());
        try{return invoke(target,"check","comms");}finally{close(target);server.stop(0);}
    }
    private static final String CHANNELS="{\"channels\":{\"email\":{\"enabled\":true,\"status\":\"CONFIGURED_REAL\",\"configurationComplete\":true},\"whatsapp\":{\"enabled\":false,\"status\":\"DISABLED\"}}}";

    @Test void anUnprotectedStatusEndpointIsNotAnAuthenticatedBridge() throws Exception {
        JsonNode result=provider(bridgeResponse(200,"application/json",CHANNELS,false),"comms");
        assertEquals("ERROR_CONFIGURACION",result.path("state").asText());
        assertEquals("BRIDGE_AUTH_NOT_ENFORCED",result.path("errorCode").asText());
    }
    @Test void htmlChallengeIsNotMisreportedAsInvalidApplicationCredentials() throws Exception {
        JsonNode view=bridgeResponse(403,"text/html","<html>private-upstream-body</html>",true);
        JsonNode result=provider(view,"comms");
        assertEquals("NO_VERIFICABLE",result.path("state").asText());
        assertEquals("UPSTREAM_ACCESS_BLOCKED",result.path("errorCode").asText());
        assertFalse(view.toString().contains("private-upstream-body"));
    }
    @Test void rejectedKeyHasASanitizedAuthenticationFailure() throws Exception {
        JsonNode result=provider(bridgeResponse(401,"application/json","{}",true),"comms");
        assertEquals("ERROR_AUTENTICACION",result.path("state").asText());
        assertEquals("SERVICE_AUTHENTICATION_FAILED",result.path("errorCode").asText());
    }
    @Test void sandboxMailboxIsNotReportedAsRealExternalDelivery() throws Exception {
        JsonNode view=bridgeResponse(200,"application/json",CHANNELS.replace("\"configurationComplete\":true","\"configurationComplete\":true,\"effectiveMode\":\"SANDBOX\""),true);
        assertEquals("SANDBOX",provider(view,"email").path("state").asText());
        assertTrue(provider(view,"email").path("lastSuccessfulAt").isNull());
    }
    @Test void remoteInfrastructureEvidenceCannotIntroduceNetworkIoIntoPassiveQueries() throws Exception {
        Object target=service(new MockEnvironment().withProperty("GYMVIP_AZURE_EVIDENCE_LOCATION","https://untrusted.example.test/evidence"),new Time());
        try{
            JsonNode azure=provider(invoke(target,"snapshot"),"azure");
            assertEquals("NO_VERIFICABLE",azure.path("state").asText());
            assertTrue(azure.path("configured").isNull());
            verifyNoInteractions(jdbc);
        }finally{close(target);}
    }
}
