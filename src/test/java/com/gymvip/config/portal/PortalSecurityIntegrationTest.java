package com.gymvip.config.portal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import java.nio.file.*;
import java.util.Comparator;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real application filters and security; PostgreSQL runs only in the isolated CI database. */
@SpringBootTest(properties={"gymvip.portal.enabled=true", "comms.push.enabled=false",
    "cors.allowed-origins=https://gymvip-frontend.vercel.app,https://gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io"})
@AutoConfigureMockMvc
class PortalSecurityIntegrationTest {
    static final Path ROOT = createFixture();
    static Path createFixture() {
        try { return PortalTestFixture.copy(Files.createTempDirectory("gymvip-portal-http-")); }
        catch (Exception failure) { throw new IllegalStateException("TEST_PORTAL_FIXTURE_UNAVAILABLE"); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("gymvip.portal.root", () -> ROOT.toString());
    }
    @Autowired MockMvc mvc;
    @Test void browserRootServesHtmlWhileJsonHealthContractRemains() throws Exception {
        mvc.perform(get("/").accept("text/html")).andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Portal fixture")))
            .andExpect(header().string("X-Frame-Options","DENY"));
        mvc.perform(get("/").accept("application/json")).andExpect(status().isOk())
            .andExpect(jsonPath("$.service").value("gymvip-backend"));
    }
    @ParameterizedTest @ValueSource(strings={"/login","/personal","/activar-cuenta","/restablecer-contrasena"})
    void directReloadOfUiPagesNeedsNoRestPrivilege(String path) throws Exception {
        mvc.perform(get(path).param("token","synthetic-not-a-credential").accept("text/html"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Portal fixture")));
    }
    @Test void anonymousRestRemainsUnauthorized() throws Exception {
        mvc.perform(get("/api/v1/accounts").accept("text/html")).andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith("application/json"));
    }
    @Test void protectedLegacyAliasKeepsItsRestSecurity() throws Exception {
        mvc.perform(get("/system/status").accept("text/html")).andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith("application/json"));
    }
    @Test void exactConfiguredPortalOriginCanPreflightLoginBehindHttpsIngress() throws Exception {
        mvc.perform(options("/api/v1/auth/login")
            .header("Origin","https://gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io")
            .header("Access-Control-Request-Method","POST").header("Access-Control-Request-Headers","Content-Type"))
            .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin",
                "https://gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io"));
    }
    @Test void similarForeignOriginIsNotAllowed() throws Exception {
        mvc.perform(options("/api/v1/auth/login")
            .header("Origin","https://gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io.evil.test")
            .header("Access-Control-Request-Method","POST"))
            .andExpect(status().isForbidden()).andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }
    @Test void memberCannotAccessPlatformEvenWhenPortalIsEnabled() throws Exception {
        mvc.perform(get("/api/v1/platform/companies").with(user("fixture").roles("CLIENTE")))
            .andExpect(status().isForbidden());
    }
    @Test void postToUiIsNotMadePublic() throws Exception {
        mvc.perform(post("/personal")).andExpect(status().isUnauthorized());
    }
    @Test void assetsHaveHeadersAndMissingAssetsNeverReturnHtml() throws Exception {
        mvc.perform(head("/assets/app-12345678.js")).andExpect(status().isOk())
            .andExpect(header().string("Content-Length","20")).andExpect(content().string(""));
        mvc.perform(get("/assets/missing.js")).andExpect(status().isNotFound()).andExpect(content().string(""));
        mvc.perform(get("/actuator/health")).andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith("application/json"));
    }
    @AfterAll static void cleanup() throws Exception {
        Path expected = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
        assertEquals(expected, ROOT.toRealPath().getParent());
        assertTrue(ROOT.getFileName().toString().startsWith("gymvip-portal-http-"));
        try (var paths = Files.walk(ROOT)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }
}
