package com.gymvip.controller;

import com.gymvip.integration.CommsServiceClient;
import com.gymvip.support.IsolatedPostgresTestConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Opt-in proof against the locally started communication service, with no external provider. */
@EnabledIfEnvironmentVariable(named = "GYMVIP_COMMS_PROOF_URL", matches = "http://127\\.0\\.0\\.1:[1-9][0-9]{0,4}")
@Import(IsolatedPostgresTestConfiguration.class)
@SpringBootTest(properties = {
        "spring.config.import=", "comms.push.enabled=false",
        "app.seed.dev-defaults-enabled=false", "app.reminders.schedule-enabled=false"
})
@AutoConfigureMockMvc
@Transactional
class ReminderCommsBridgeIntegrationTest {
    private static final String KEY = "local-comms-fixture-key";

    @DynamicPropertySource
    static void configureLocalBridge(DynamicPropertyRegistry registry) {
        registry.add("app.comms.url", () -> System.getenv("GYMVIP_COMMS_PROOF_URL"));
        registry.add("app.comms.token", () -> KEY);
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Clock clock;
    @Autowired private CommsServiceClient bridge;

    @Test
    void evaluationDispatchesOnceAndOnlyOriginatingCompanyCanReadItsHistory() throws Exception {
        assertThat(bridge.getWhatsAppChannelStatus().get("status")).isEqualTo("SIMULATION");
        var invalidKey = new CommsServiceClient(System.getenv("GYMVIP_COMMS_PROOF_URL"), "incorrect-fixture-key");
        assertThat(invalidKey.getWhatsAppChannelStatus().get("status")).isEqualTo("UNVERIFIED");

        var company = createScope();
        var outsider = createScope();
        var operator = createAccount(company, "ADMIN");
        var outsideOperator = createAccount(outsider, "RECEPCION");
        var client = createMember(company);
        var period = createEligiblePeriod(client, company.organizationId(), operator);
        String search = "FixtureDistribuido";
        LocalDate now = LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));
        String requestId = "REM-" + period + "-ANTICIPATION_7-" + now + "-WHATSAPP";

        mvc.perform(post("/api/v1/reminders/evaluate")
                        .with(user(outsideOperator + "@example.test").roles("RECEPCION")))
                .andExpect(status().isForbidden());
        assertThat(attempts(search)).isEmpty();

        for (int iteration = 0; iteration < 2; iteration++) {
            mvc.perform(post("/api/v1/reminders/evaluate").with(user(operator + "@example.test").roles("ADMIN")))
                    .andExpect(status().isOk());
        }

        var attempts = attempts(search);
        assertThat(attempts).singleElement().satisfies(attempt -> {
            assertThat(attempt.get("requestId")).isEqualTo(requestId);
            assertThat(attempt.get("templateName")).isEqualTo("recordatorio_vencimiento");
            assertThat(attempt.get("status")).isEqualTo("DESCONOCIDO");
            assertThat(attempt.get("attemptCount")).isEqualTo(1);
        });
        assertThat(jdbc.queryForMap("""
                SELECT dispatch_organization_id, dispatch_branch_id, external_delivery_id, status
                FROM sent_reminder_dispatches WHERE idempotency_key = ?
                """, requestId)).containsEntry("dispatch_organization_id", company.organizationId())
                .containsEntry("dispatch_branch_id", company.branchId())
                .containsEntry("status", "DESCONOCIDO")
                .containsEntry("external_delivery_id", attempts.getFirst().get("externalMessageId"));
        mvc.perform(get("/api/v1/communications").with(user(operator + "@example.test").roles("ADMIN"))
                        .param("search", search).param("channel", "WHATSAPP"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].requestId").value(requestId));
        mvc.perform(get("/api/v1/communications").with(user(outsideOperator + "@example.test").roles("RECEPCION"))
                        .param("search", search))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> attempts(String search) {
        var page = bridge.getCommunications(null, "WHATSAPP", search, 0, 10);
        assertThat(page).doesNotContainKey("warning");
        return (List<Map<String, Object>>) page.get("content");
    }

    private Scope createScope() {
        UUID organization = UUID.randomUUID(), branch = UUID.randomUUID();
        jdbc.update("INSERT INTO organizations(id, code, name, is_published) VALUES (?, ?, 'QA Distribuido', false)",
                organization, organization.toString());
        jdbc.update("""
                INSERT INTO branches(id, organization_id, code, name, status, is_published)
                VALUES (?, ?, ?, 'QA Distribuido', 'ACTIVO', false)
                """, branch, organization, branch.toString());
        return new Scope(organization, branch);
    }

    private UUID createAccount(Scope scope, String role) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,status,must_change_password,directory_only)
                VALUES (?,?,'unused-synthetic',?,?,'ACTIVO',false,false)
                """, id, id + "@example.test", scope.organizationId(), scope.branchId());
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)", id, role);
        return id;
    }

    private UUID createMember(Scope scope) {
        UUID id = createAccount(scope, "CLIENTE");
        jdbc.update("""
                INSERT INTO clients(id,account_id,first_name,last_name,birth_date,member_code,branch_id,status,phone,consent_whatsapp)
                VALUES (?,?,'FixtureDistribuido','Socio',DATE '1990-01-01',?,?,'ACTIVO','+12025550112',true)
                """, id, id, "CD-" + id.toString().substring(0, 8), scope.branchId());
        return id;
    }

    private UUID createEligiblePeriod(UUID client, UUID organization, UUID operator) {
        LocalDate end = LocalDate.now(clock.withZone(ZoneId.of("America/Lima"))).plusDays(7);
        LocalDate start = end.minusDays(30);
        UUID plan = UUID.randomUUID(), version = UUID.randomUUID(), contract = UUID.randomUUID(), period = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO plans(id,organization_id,name,duration_days,price_pen,access_mode,max_members)
                VALUES (?,?,'Plan sintético',30,100,'INDIVIDUAL',1)
                """, plan, organization);
        jdbc.update("""
                INSERT INTO plan_versions(id,plan_id,version_number,name,duration_days,price_pen,access_mode,max_members)
                VALUES (?,?,1,'Plan sintético',30,100,'INDIVIDUAL',1)
                """, version, plan);
        jdbc.update("""
                INSERT INTO memberships(id,client_id,plan_version_id,start_date,end_date,status)
                VALUES (?,?,?,?,?,'VIGENTE')
                """, contract, client, version, start, end);
        jdbc.update("""
                INSERT INTO membership_periods(id,membership_id,plan_version_id,start_date,end_date,created_at,policy_text)
                VALUES (?,?,?,?,?,?,'QA Distribuido')
                """, period, contract, version, start, end, LocalDateTime.now(clock));
        jdbc.update("""
                INSERT INTO payment_records(id,membership_id,period_id,amount_pen,currency,payment_method,registered_by_account_id,payment_timestamp_utc)
                VALUES (?,?,?,100,'PEN','EFECTIVO',?,?)
                """, UUID.randomUUID(), contract, period, operator, LocalDateTime.now(clock));
        return period;
    }

    private record Scope(UUID organizationId, UUID branchId) {}
}
