package com.gymvip.service;

import com.gymvip.integration.ApiPeruDevRucClient;
import com.gymvip.integration.ApiPeruDevRucClient.Lookup;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CompanyRucLookupServiceTest {
    final ApiPeruDevRucClient provider = mock(ApiPeruDevRucClient.class);
    final Instant now = Instant.parse("2026-12-01T12:00:00Z");
    final Clock clock = mock(Clock.class);
    final String ruc = "20100070970";
    final Lookup found = new Lookup(true, "FOUND", false, "Resultado", ruc, "Registro SAC", "ACTIVO", "HABIDO", null, now);

    CompanyRucLookupServiceTest() { when(clock.instant()).thenReturn(now); }

    @Test void invalidAndMissingConfigurationNeverExposeProviderDetails() {
        var service = new CompanyRucLookupService(provider, clock, 10, 100);
        assertEquals("INVALID_RUC", service.publicLookup("texto privado", "ip").code());
        assertNull(service.publicLookup(null, "ip").ruc());
        verifyNoInteractions(provider);
        when(provider.lookup(ruc)).thenReturn(new Lookup(false, "PROVIDER_NOT_CONFIGURED", false,
                "private configuration detail", ruc, null, null, null, null, now));
        assertFalse(service.publicLookup(ruc, "ip").message().contains("private"));
    }

    @Test void requestsShareCacheAndExpireAt24Hours() {
        var service = new CompanyRucLookupService(provider, clock, 10, 100);
        when(provider.lookup(ruc)).thenReturn(found);
        assertFalse(service.publicLookup(ruc, "one").cached());
        assertTrue(service.lookup(ruc).cached());
        when(clock.instant()).thenReturn(now.plus(Duration.ofHours(24)));
        service.lookup(ruc);
        verify(provider, times(2)).lookup(ruc);
    }

    @Test void ratesApplyEvenToCacheHitsAndExpireIndependently() {
        var service = new CompanyRucLookupService(provider, clock, 1, 2);
        when(provider.lookup(ruc)).thenReturn(found);
        assertTrue(service.publicLookup(ruc, "ip").success());
        assertEquals("RATE_LIMITED", service.publicLookup(ruc, "ip").code());
        when(clock.instant()).thenReturn(now.plusSeconds(301));
        assertTrue(service.publicLookup(ruc, "ip").success());
        assertEquals("RATE_LIMITED", service.publicLookup(ruc, "other").code());
        when(clock.instant()).thenReturn(now.plusSeconds(3902));
        assertTrue(service.publicLookup(ruc, "other").success());
    }

    @Test void concurrentRequestsShareOneProviderCall() throws Exception {
        var service = new CompanyRucLookupService(provider, clock, 10, 100);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(provider.lookup(ruc)).thenAnswer(invocation -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return found;
        });
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> service.lookup(ruc));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var second = workers.submit(() -> service.lookup(ruc));
            release.countDown();
            assertTrue(first.get().success());
            assertTrue(second.get().success());
        }
        verify(provider).lookup(ruc);
    }
}
