package com.gymvip.config.portal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.*;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class PortalRoutingFilterTest {
    @TempDir Path folder;
    PortalRoutingFilter filter;
    MockFilterChain chain;
    MockHttpServletResponse response;
    @BeforeEach void setup() throws Exception {
        PortalTestFixture.copy(folder);
        filter = new PortalRoutingFilter(PortalBundle.load(folder));
        chain = new MockFilterChain(); response = new MockHttpServletResponse();
    }
    void request(String method, String path, String accept) throws Exception {
        var request = new MockHttpServletRequest(method, path);
        if (accept != null) request.addHeader("Accept", accept);
        filter.doFilter(request, response, chain);
    }
    @ParameterizedTest @ValueSource(strings={"/login","/personal","/activar-cuenta","/restablecer-contrasena"})
    void knownPagesServeHtmlWithoutGrantingRestPermissions(String path) throws Exception {
        request("GET", path, "text/html");
        assertEquals(200, response.getStatus()); assertTrue(response.getContentAsString().contains("Portal fixture"));
        assertNull(chain.getRequest()); assertEquals("no-store", response.getHeader("Cache-Control"));
        assertEquals("DENY", response.getHeader("X-Frame-Options"));
        assertTrue(response.getHeader("Content-Security-Policy").contains("frame-ancestors 'none'"));
    }
    @Test void rootHtmlDoesNotReplaceTheHealthJsonContract() throws Exception {
        request("GET", "/", "text/html"); assertTrue(response.getContentAsString().contains("Portal fixture"));
    }
    @ParameterizedTest @ValueSource(strings={"application/json","*/*","text/html;q=0,application/json","text/html;q=0.2,application/json;q=1"})
    void rootJsonStillDelegatesToHealthController(String accept) throws Exception {
        request("GET", "/", accept); assertNotNull(chain.getRequest()); assertEquals("", response.getContentAsString());
    }
    @ParameterizedTest @ValueSource(strings={"/api","/api/v1/accounts","/health","/health/readiness","/actuator/health","/system/status","/error"})
    void protectedAndHealthPathsNeverReceiveTheSpa(String path) throws Exception {
        request("GET", path, "text/html"); assertNotNull(chain.getRequest()); assertEquals("", response.getContentAsString());
    }
    @Test void postToAPageIsNotGrantedPublicAccess() throws Exception {
        request("POST", "/personal", "text/html"); assertNotNull(chain.getRequest()); assertEquals("", response.getContentAsString());
    }
    @Test void unknownPagesAreNotAnUnlimitedFallback() throws Exception {
        request("GET", "/not-a-portal-route", "text/html"); assertNotNull(chain.getRequest());
    }
    @Test void fingerprintedAssetUsesImmutableCacheAndCorrectContentType() throws Exception {
        request("GET", "/assets/app-12345678.js", "*/*"); assertEquals("const portal = true;", response.getContentAsString());
        assertEquals("public, max-age=31536000, immutable", response.getHeader("Cache-Control"));
        assertTrue(response.getContentType().contains("javascript")); assertEquals("nosniff", response.getHeader("X-Content-Type-Options"));
    }
    @Test void headAdvertisesTheAssetLengthWithoutSendingItsBody() throws Exception {
        request("HEAD", "/assets/app-12345678.js", "*/*"); assertEquals(200, response.getStatus());
        assertEquals(20, response.getContentLength()); assertEquals(0, response.getContentAsByteArray().length);
    }
    @ParameterizedTest @ValueSource(strings={"/assets/missing.js","/assets/../index.html","/assets/missing.map"})
    void missingOrInvalidAssetsReturn404WithoutHtml(String path) throws Exception {
        request("GET", path, "*/*"); assertEquals(404,response.getStatus()); assertEquals("",response.getContentAsString());
    }
}
