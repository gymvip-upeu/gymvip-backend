package com.gymvip.util;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PilotDataMigrationTest {
    @Test void refusesReversedOrNonPilotDestinations() {
        assertDoesNotThrow(() -> PilotDataMigration.validateEndpoints(
                "jdbc:postgresql://dpg-fixture.oregon-postgres.render.com/gymvip_test",
                "jdbc:postgresql://pg-gymvip-pilot-061cddc.postgres.database.azure.com/gymvip_pilot_core"));
        for (String destination : List.of("jdbc:postgresql://prod.postgres.database.azure.com/gymvip_pilot_core",
                "jdbc:postgresql://pg-gymvip-pilot-061cddc.postgres.database.azure.com/postgres",
                "jdbc:postgresql://pg-gymvip-pilot-061cddc.postgres.database.azure.com/gymvip_pilot_core?user=owner")) {
            assertThrows(IllegalArgumentException.class, () -> PilotDataMigration.validateEndpoints(
                    "jdbc:postgresql://dpg-fixture.oregon-postgres.render.com/gymvip_test", destination));
        }
    }
    @Test void doesNotReplayCredentialsOrEffectsOrDowngradeRelease() {
        for (String table : List.of("sessions", "password_reset_tokens", "member_device_tokens",
                "notification_outbox", "account_email_changes", "attendance_terminal_challenges",
                "member_access_invitations", "app_releases", "reminder_configurations", "flyway_schema_history")) {
            assertFalse(PilotDataMigration.includedTable(table), table);
        }
        for (String table : List.of("accounts", "account_roles", "clients", "memberships", "payment_records",
                "membership_financials", "commission_ledger", "managed_images", "platform_support_tickets")) {
            assertTrue(PilotDataMigration.includedTable(table), table);
        }
    }
    @Test void onlyMapsSameEmailAndRefusesAccountIdentityCollision() {
        var aliases=PilotDataMigration.accountAliases(
                List.of(Map.of("id","source","email","ADMIN@EXAMPLE.TEST")),
                List.of(Map.of("id","target","email","admin@example.test")));
        assertEquals(Map.of("source","target"),aliases);
        assertThrows(IllegalStateException.class,()->PilotDataMigration.accountAliases(
                List.of(Map.of("id","same","email","one@example.test")),
                List.of(Map.of("id","same","email","two@example.test"))));
    }
    @Test void preservesPasswordAndMfaAndOnlyRebasesInternalMedia() {
        var original=new LinkedHashMap<String,Object>(Map.of("id","source","password_hash","bcrypt-test",
                "totp_secret","totp-test","mfa_enabled",true,"avatar_url",
                "https://gymvip-backend.onrender.com/api/v1/public/media/fixture"));
        var row=PilotDataMigration.transform("accounts",original,Map.of("source","target"),Set.of());
        assertEquals("target",row.get("id"));
        assertEquals("bcrypt-test",row.get("password_hash"));
        assertEquals("totp-test",row.get("totp_secret"));
        assertEquals(true,row.get("mfa_enabled"));
        assertEquals("/api/v1/public/media/fixture",row.get("avatar_url"));
        assertTrue(row.get("avatar_url").toString().length()<=100);
        assertEquals("source",original.get("id"));
        assertEquals("https://external.example/image.jpg",PilotDataMigration.transform("supplements",
                Map.of("image_url","https://external.example/image.jpg"),Map.of(),Set.of()).get("image_url"));
        assertEquals("https://gymvip-backend.onrender.com/unrelated",PilotDataMigration.transform("accounts",
                Map.of("avatar_url","https://gymvip-backend.onrender.com/unrelated"),Map.of(),Set.of()).get("avatar_url"));
    }
    @Test void ordersParentsAndRejectsDependencyCycle() {
        assertEquals(List.of("organizations","branches","accounts"),PilotDataMigration.orderTables(Map.of(
                "accounts",Set.of("branches"),"branches",Set.of("organizations"),"organizations",Set.of())));
        assertThrows(IllegalStateException.class,()->PilotDataMigration.orderTables(Map.of("a",Set.of("b"),"b",Set.of("a"))));
    }
    @Test void reviewProtectsCredentialsAndPersonalIdentifiers() {
        assertEquals("[PROTEGIDO]",PilotDataMigration.reviewValue("accounts","password_hash","never-display"));
        assertEquals("[PROTEGIDO]",PilotDataMigration.reviewValue("accounts","totp_secret","never-display"));
        assertFalse(PilotDataMigration.reviewValue("accounts","email","persona@example.test").contains("persona@"));
        assertEquals("****1234",PilotDataMigration.reviewValue("documents","document_number","00001234"));
        assertEquals("129.90",PilotDataMigration.reviewValue("plans","price_pen",new java.math.BigDecimal("129.90")));
        assertEquals("[texto: 18 caracteres]",PilotDataMigration.reviewValue("audit_events","details","private-event-body"));
    }
    @Test void sqlDiagnosticsNeverExposeRowValuesOrCredentials() {
        var error=new java.sql.SQLException("private row and password", "23505");
        assertEquals("23505",PilotDataMigration.failureCode(error));
    }}
