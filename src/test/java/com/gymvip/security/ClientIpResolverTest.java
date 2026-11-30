package com.gymvip.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;

class ClientIpResolverTest {
    @Test
    void rewrittenServletPeerConfigurationFailsClosedAtStartup() {
        var resolver = new ClientIpResolver("");
        ReflectionTestUtils.setField(resolver, "environment", new MockEnvironment().withProperty("server.forward-headers-strategy", "framework"));
        assertThrows(IllegalStateException.class, resolver::verifyRawPeerConfiguration);
    }

    @Test
    void arbitraryForwardedHeadersCannotChangeUntrustedPeer() {
        var request = request("192.0.2.10", "198.51.100.1");
        request.addHeader("X-Real-IP", "203.0.113.3");
        request.addHeader("Forwarded", "for=203.0.113.4");
        assertEquals("192.0.2.10", new ClientIpResolver("").resolve(request));
    }

    @Test
    void trustedProxyUsesNearestUntrustedHopInsteadOfSpoofedLeftmostAddress() {
        var resolver = new ClientIpResolver("127.0.0.1,192.0.2.20");
        assertEquals("198.51.100.30", resolver.resolve(request("127.0.0.1", "203.0.113.99, 198.51.100.30, 192.0.2.20")));
    }

    @Test
    void malformedProxyHeaderFallsBackToActualPeer() {
        var resolver = new ClientIpResolver("127.0.0.1");
        assertEquals("127.0.0.1", resolver.resolve(request("127.0.0.1", "not-an-ip, 198.51.100.30")));
        assertThrows(IllegalArgumentException.class, () -> new ClientIpResolver("proxy.example.test"));
    }

    private MockHttpServletRequest request(String peer, String forwarded) {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr(peer);
        request.addHeader("X-Forwarded-For", forwarded);
        return request;
    }
}
