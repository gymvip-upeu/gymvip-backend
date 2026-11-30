package com.gymvip.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.filter.CorsFilter;
import static org.junit.jupiter.api.Assertions.*;

class PublicPortalCorsTest {
    private MockHttpServletResponse request(String path,String origin,String method,String requestedMethod) throws Exception {
        var security=new SecurityConfig(null,new ObjectMapper());
        ReflectionTestUtils.setField(security,"allowedOrigins","https://backoffice.example.test");
        var filter=new CorsFilter(security.corsConfigurationSource());
        var request=new MockHttpServletRequest(method,path);
        request.addHeader("Origin",origin);
        if(requestedMethod!=null) request.addHeader("Access-Control-Request-Method",requestedMethod);
        var response=new MockHttpServletResponse();
        filter.doFilter(request,response,(req,res)->res.getWriter().write("ok"));
        return response;
    }
    @Test void officialPortalCanReadPublicDirectoryWithoutCredentialedCors() throws Exception {
        var response=request("/api/v1/public/gyms","https://gymvip.vercel.app","GET",null);
        assertEquals(200,response.getStatus());
        assertEquals("https://gymvip.vercel.app",response.getHeader("Access-Control-Allow-Origin"));
        assertNull(response.getHeader("Access-Control-Allow-Credentials"));
    }
    @Test void officialPortalCanPreflightPublicRegistration() throws Exception {
        var response=request("/api/v1/public/company-requests","https://gymvip.vercel.app","OPTIONS","POST");
        assertEquals(200,response.getStatus());
        assertEquals("https://gymvip.vercel.app",response.getHeader("Access-Control-Allow-Origin"));
        assertNull(response.getHeader("Access-Control-Allow-Credentials"));
    }
    @Test void publicPortalOriginDoesNotAcquireBackofficeCorsAccess() throws Exception {
        assertEquals(403,request("/api/v1/accounts","https://gymvip.vercel.app","GET",null).getStatus());
    }
    @Test void similarlyNamedUntrustedOriginRemainsRejected() throws Exception {
        assertEquals(403,request("/api/v1/public/gyms","https://gymvip.vercel.app.attacker.test","GET",null).getStatus());
    }
    @Test void configuredBackofficeOriginRetainsExistingAccess() throws Exception {
        var response=request("/api/v1/accounts","https://backoffice.example.test","GET",null);
        assertEquals(200,response.getStatus());
        assertEquals("true",response.getHeader("Access-Control-Allow-Credentials"));
    }
}
