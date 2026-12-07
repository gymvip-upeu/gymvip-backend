package com.gymvip.controller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Exercises the real Flyway catalog and public HTTP contract in the isolated PostgreSQL suite. */
@SpringBootTest(properties = "comms.push.enabled=false")
@AutoConfigureMockMvc
@Transactional
class AndroidReleaseManifestIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    private static final String PATH = "/api/v1/app/releases/latest";
    private String registrationSql() throws Exception {
        return new ClassPathResource("db/migration/V66__android_release_20.sql").getContentAsString(StandardCharsets.UTF_8);
    }

    @Test void announcesTheVerifiedPublishedArtifactWithoutAuthentication() throws Exception {
        mvc.perform(get(PATH).param("platform", "ANDROID").param("channel", "PRODUCTION"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.available").value(true))
            .andExpect(jsonPath("$.versionCode").value(20)).andExpect(jsonPath("$.versionName").value("1.1.18"))
            .andExpect(jsonPath("$.sha256Checksum").value("a28a051feeb205dce577b3fc76ee8661546220a80cf8692cdcda006fbbe671eb"))
            .andExpect(jsonPath("$.fileSizeBytes").value(36831893))
            .andExpect(jsonPath("$.downloadUrl").value("https://github.com/gymvip-upeu/gymvip-mobile/releases/download/v1.1.18-build20/GYM_VIP_1.1.18_build20.apk"));
    }

    @ParameterizedTest @ValueSource(ints = {1, 19})
    void olderInstallationsReceiveAnOptionalUpdate(int installedVersion) throws Exception {
        mvc.perform(get(PATH).param("currentVersionCode", Integer.toString(installedVersion)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.updateAvailable").value(true))
            .andExpect(jsonPath("$.updateRequired").value(false))
            .andExpect(jsonPath("$.minSupportedVersionCode").value(1));
    }

    @Test void theInstalledCurrentVersionIsNotOfferedAsANewUpdate() throws Exception {
        mvc.perform(get(PATH).param("currentVersionCode", "20"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.updateAvailable").value(false))
            .andExpect(jsonPath("$.updateRequired").value(false));
    }

    @ParameterizedTest @ValueSource(strings = {"IOS", "DESKTOP"})
    void otherPlatformsDoNotReceiveTheAndroidArtifact(String platform) throws Exception {
        mvc.perform(get(PATH).param("platform", platform))
            .andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false))
            .andExpect(jsonPath("$.downloadUrl").doesNotExist());
    }

    @Test void anotherChannelDoesNotReceiveTheProductionArtifact() throws Exception {
        mvc.perform(get(PATH).param("channel", "PREVIEW"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false))
            .andExpect(jsonPath("$.downloadUrl").doesNotExist());
    }

    @ParameterizedTest @ValueSource(strings = {"ANDROID", "android"})
    void identicalMetadataDoesNotRewriteTheExistingPublication(String platform) throws Exception {
        assertEquals(1, jdbc.update("UPDATE app_releases SET platform=?, channel='production' WHERE UPPER(platform)='ANDROID' AND version_code=20", platform));
        String query = "SELECT id, platform, channel, published_at_utc, sha256_checksum, is_active FROM app_releases WHERE UPPER(platform)='ANDROID' AND version_code=20";
        var before = jdbc.queryForMap(query);
        jdbc.execute(registrationSql());
        assertEquals(before, jdbc.queryForMap(query));
    }

    @ParameterizedTest @ValueSource(strings = {"ANDROID", "android", "Android"})
    void conflictingMetadataStopsBeforeReplacingTheArtifact(String platform) throws Exception {
        assertEquals(1, jdbc.update("UPDATE app_releases SET platform=?, sha256_checksum=? WHERE UPPER(platform)='ANDROID' AND version_code=20", platform, "0".repeat(64)));
        String sql = registrationSql();
        var failure = assertThrows(DataAccessException.class, () -> jdbc.execute(sql));
        var cause = assertInstanceOf(SQLException.class, failure.getMostSpecificCause());
        assertEquals("P0001", cause.getSQLState());
    }

    @ParameterizedTest @ValueSource(strings = {"ANDROID", "android"})
    void aDeliberatelyDisabledPublicationIsNotReactivated(String platform) throws Exception {
        assertEquals(1, jdbc.update("UPDATE app_releases SET platform=?, is_active=false WHERE UPPER(platform)='ANDROID' AND version_code=20", platform));
        jdbc.execute(registrationSql());
        mvc.perform(get(PATH)).andExpect(status().isOk())
            .andExpect(jsonPath("$.available").value(false)).andExpect(jsonPath("$.downloadUrl").doesNotExist());
    }

    @Test void ambiguousPlatformVariantsStopRegistration() throws Exception {
        jdbc.update("""
            INSERT INTO app_releases(id,platform,version_code,version_name,channel,download_url,
                sha256_checksum,file_size_bytes,release_notes,min_supported_version_code,is_mandatory,is_active)
            SELECT ?,'android',version_code,version_name,channel,download_url,sha256_checksum,
                file_size_bytes,release_notes,min_supported_version_code,is_mandatory,is_active
            FROM app_releases WHERE platform='ANDROID' AND version_code=20
            """, java.util.UUID.randomUUID());
        String sql = registrationSql();
        var failure = assertThrows(DataAccessException.class, () -> jdbc.execute(sql));
        var cause = assertInstanceOf(SQLException.class, failure.getMostSpecificCause());
        assertEquals("P0001", cause.getSQLState());
    }
}
