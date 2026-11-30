package com.gymvip.service;

import com.gymvip.features.payments.application.HttpCulqiClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class CulqiHttpBoundsTest {
    @Test @org.junit.jupiter.api.Timeout(6) void stalledBodyAfterHeadersAlsoHasAReadDeadline() throws Exception {
        var release=new java.util.concurrent.CountDownLatch(1);
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            try {
                exchange.sendResponseHeaders(200,8);exchange.getResponseBody().write('x');exchange.getResponseBody().flush();
                release.await(4,java.util.concurrent.TimeUnit.SECONDS);
            } catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
            finally{exchange.close();}
        });
        server.start();
        try {
            var builder=mock(RestClient.Builder.class,RETURNS_SELF);when(builder.build()).thenReturn(mock(RestClient.class));
            new HttpCulqiClient(builder,"sk_test_fixture",false,500,150);
            var factory=org.mockito.ArgumentCaptor.forClass(ClientHttpRequestFactory.class);verify(builder).requestFactory(factory.capture());
            long start=System.nanoTime();
            assertThrows(java.io.IOException.class,()->{
                try(var response=factory.getValue().createRequest(java.net.URI.create("http://127.0.0.1:"+server.getAddress().getPort()),org.springframework.http.HttpMethod.GET).execute()){
                    response.getBody().readAllBytes();
                }
            });
            assertTrue(java.time.Duration.ofNanos(System.nanoTime()-start).toMillis()<2500,"Read timeout must cover a stalled body, not only headers");
        } finally {release.countDown();server.stop(0);}
    }
    @Test void invalidTimeoutConfigurationIsRejectedAtStartup() {
        for(int value:new int[]{0,-1,120001})assertThrows(IllegalArgumentException.class,
                ()->new HttpCulqiClient(RestClient.builder(),"",false,value,1000));
        assertThrows(IllegalArgumentException.class,()->new HttpCulqiClient(RestClient.builder(),"",false,1000,0));
    }
    @Test @org.junit.jupiter.api.Timeout(5) void stalledLocalResponseIsBoundedWithoutCallingCulqi() throws Exception {
        var release=new java.util.concurrent.CountDownLatch(1);
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            try {release.await(3,java.util.concurrent.TimeUnit.SECONDS);exchange.sendResponseHeaders(200,-1);}
            catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
            finally{exchange.close();}
        });
        server.start();
        try {
            var builder=mock(RestClient.Builder.class,RETURNS_SELF);when(builder.build()).thenReturn(mock(RestClient.class));
            new HttpCulqiClient(builder,"sk_test_fixture",false,500,150);
            var captured=org.mockito.ArgumentCaptor.forClass(ClientHttpRequestFactory.class);
            verify(builder).requestFactory(captured.capture());
            var request=captured.getValue().createRequest(java.net.URI.create("http://127.0.0.1:"+server.getAddress().getPort()),org.springframework.http.HttpMethod.GET);
            assertThrows(java.io.IOException.class,request::execute);
        } finally {release.countDown();server.stop(0);}
    }
    @Test void productionTransportAlwaysHasAnExplicitBoundedRequestFactory() {
        RestClient.Builder builder=mock(RestClient.Builder.class,RETURNS_SELF);
        when(builder.build()).thenReturn(mock(RestClient.class));
        new HttpCulqiClient(builder,"sk_test_fixture",false);
        verify(builder).requestFactory(any(ClientHttpRequestFactory.class));
    }
}
