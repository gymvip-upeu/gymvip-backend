package com.gymvip.config.portal;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PortalBundleTest {
    @TempDir Path folder;
    private Path fixture() throws Exception {
        return PortalTestFixture.copy(folder);
    }
    private void edit(String key, Object value) throws Exception {
        var mapper = new ObjectMapper();
        var manifest = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(Files.readString(folder.resolve("portal-manifest.json")));
        manifest.set(key, mapper.valueToTree(value));
        Files.writeString(folder.resolve("portal-manifest.json"), mapper.writeValueAsString(manifest));
    }
    @Test void verifiesSourceInventoryHeadersAndActualBytes() throws Exception {
        var bundle = PortalBundle.load(fixture());
        assertEquals("a".repeat(40), bundle.sourceSha());
        assertTrue(bundle.routes().contains("/activar-cuenta"));
        assertEquals("no-store", bundle.headers().get("Cache-Control"));
        assertNotNull(bundle.asset("/assets/app-12345678.js"));
        assertNull(bundle.asset("/assets/missing.js"));
    }
    @Test void changedBytesAreRejected() throws Exception {
        fixture(); Files.writeString(folder.resolve("dist/index.html"), "changed");
        assertThrows(IllegalStateException.class, () -> PortalBundle.load(folder));
    }
    @Test void extraFileCannotBecomePublic() throws Exception {
        fixture(); Files.writeString(folder.resolve("dist/.env"), "private fixture");
        assertThrows(IllegalStateException.class, () -> PortalBundle.load(folder));
    }
    @Test void missingFileStopsStartup() throws Exception {
        fixture(); Files.delete(folder.resolve("dist/index.html"));
        assertThrows(IllegalStateException.class, () -> PortalBundle.load(folder));
    }
    @Test void dirtySourceIsRejected() throws Exception {
        fixture(); edit("sourceTreeClean", false);
        assertThrows(IllegalStateException.class, () -> PortalBundle.load(folder));
    }
    @Test void reservedApiRouteIsRejected() throws Exception {
        fixture(); edit("routes", List.of("/", "/api/v1/accounts"));
        assertThrows(IllegalStateException.class, () -> PortalBundle.load(folder));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"/system/status","/error"})
    void protectedLegacyAndErrorRoutesCannotBecomePublicPages(String route) throws Exception {
        fixture(); edit("routes", List.of("/", "/login", "/activar-cuenta", "/restablecer-contrasena", route));
        assertThrows(IllegalStateException.class, () -> PortalBundle.load(folder));
    }
    @Test void extraHeaderCannotExposeACookie() throws Exception {
        fixture(); edit("headers", Map.of("Set-Cookie", "fixture=forbidden"));
        assertThrows(IllegalStateException.class, () -> PortalBundle.load(folder));
    }
    @Test void absoluteApiConfigurationIsRejected() throws Exception {
        fixture(); edit("apiBaseUrl", "https://wrong.example.test");
        assertThrows(IllegalStateException.class, () -> PortalBundle.load(folder));
    }
    @Test void duplicateRoutesAreRejected() throws Exception {
        fixture(); edit("routes", List.of("/", "/login", "/login"));
        assertThrows(IllegalStateException.class, () -> PortalBundle.load(folder));
    }
    @Test void symbolicLinkIsNeverFollowed() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        fixture(); Files.delete(folder.resolve("dist/index.html"));
        Files.createSymbolicLink(folder.resolve("dist/index.html"), folder.resolve("portal-manifest.json"));
        assertThrows(IllegalStateException.class, () -> PortalBundle.load(folder));
    }
}
