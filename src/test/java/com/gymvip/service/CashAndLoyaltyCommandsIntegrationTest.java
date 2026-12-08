package com.gymvip.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Current command endpoints, real PostgreSQL rows, isolated tenants and automatic rollback. */
@SpringBootTest(properties = {"spring.config.import=", "comms.push.enabled=false", "GYMVIP_POS_SANDBOX_ENABLED=true"})
@org.springframework.context.annotation.Import(com.gymvip.support.IsolatedPostgresTestConfiguration.class)
@AutoConfigureMockMvc
@Transactional
class CashAndLoyaltyCommandsIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired Environment environment;

    private final UUID organization = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();
    private final UUID member = UUID.randomUUID();
    private final UUID client = UUID.randomUUID();
    private final String actorEmail = actor + "@example.test";

    @BeforeEach
    void fixtures() {
        assertEquals("gymvip-backend-test", environment.getProperty("spring.application.name"));
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            assertEquals("PostgreSQL", connection.getMetaData().getDatabaseProductName());
            assertTrue(connection.getMetaData().getURL().matches(
                    "^jdbc:postgresql://(?:127\\.0\\.0\\.1|localhost|\\[::1\\])(?::\\d+)?/.*"),
                    "These integration fixtures require a loopback PostgreSQL test datasource.");
            return null;
        });
        String schema = jdbc.queryForObject("SELECT current_schema()", String.class);
        assertNotEquals("public", schema, "Integration fixtures require an isolated test schema.");
        assertEquals(environment.getProperty("spring.datasource.hikari.schema"), schema);

        jdbc.update("INSERT INTO organizations(id,code,name,status) VALUES(?,?,?,'ACTIVO')",
                organization, organization.toString(), "Caja y fidelización QA");
        jdbc.update("INSERT INTO branches(id,organization_id,code,name,status) VALUES(?,?,?,?,'ACTIVO')",
                branch, organization, branch.toString(), "Sede sintética QA");
        account(actor, actorEmail, "ADMIN_EMPRESA");
        account(member, member + "@example.test", "CLIENTE");
        jdbc.update("""
                INSERT INTO clients(id,account_id,branch_id,member_code,first_name,last_name,birth_date,status)
                VALUES(?,?,?,?,'Socio','Sintético',DATE '1990-01-01','ACTIVO')
                """, client, member, branch, client.toString().substring(0, 16));
    }

    private void account(UUID id, String email, String role) {
        jdbc.update("""
                INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,status)
                VALUES(?,?,'unused-test-fixture',?,?,'ACTIVO')
                """, id, email, organization, branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)", id, role);
    }

    private RequestPostProcessor staff() {
        return user(actorEmail).authorities(new SimpleGrantedAuthority("ROLE_ADMIN_EMPRESA"),
                new SimpleGrantedAuthority("payments.read"), new SimpleGrantedAuthority("payments.create"),
                new SimpleGrantedAuthority("members.read"), new SimpleGrantedAuthority("members.update"));
    }

    private ResultActions cash(String path, Map<String, Object> command) throws Exception {
        return mvc.perform(post("/api/v1/finance/cash-registers" + path)
                .param("organizationId", organization.toString()).param("branchId", branch.toString())
                .with(staff()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(command)));
    }

    private JsonNode body(ResultActions response) throws Exception {
        return json.readTree(response.andReturn().getResponse().getContentAsString());
    }

    @Test
    void sandboxCashClosesAgainstItsRealLedgerAndReplaysWithoutDuplicatingMoney() throws Exception {
        UUID openRequest = UUID.randomUUID();
        Map<String, Object> opening = Map.of("requestId", openRequest, "openingPen", new BigDecimal("200.00"),
                "notes", "Apertura sintética QA");
        JsonNode opened = body(cash("/open", opening).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ABIERTA")).andExpect(jsonPath("$.revision").value(0)));
        UUID register = UUID.fromString(opened.path("registerId").asText());
        assertEquals("SANDBOX", jdbc.queryForObject("SELECT payment_environment FROM cash_registers WHERE id=?", String.class, register));
        assertEquals(new BigDecimal("200.00"), jdbc.queryForObject("SELECT expected_closing_pen FROM cash_registers WHERE id=?", BigDecimal.class, register));

        cash("/open", Map.of("requestId", UUID.randomUUID(), "openingPen", new BigDecimal("200.00"), "notes", "Otra apertura QA"))
                .andExpect(status().isConflict());
        cash("/open", opening).andExpect(status().isOk()).andExpect(jsonPath("$.registerId").value(register.toString()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM cash_registers WHERE organization_id=? AND branch_id=?", Integer.class, organization, branch));

        UUID movementRequest = UUID.randomUUID();
        Map<String, Object> movement = Map.of("requestId", movementRequest, "expectedRevision", 0,
                "type", "INGRESO", "method", "EFECTIVO", "amountPen", new BigDecimal("50.00"),
                "concept", "Ingreso sintético QA", "reference", "QA-" + movementRequest);
        JsonNode moved = body(cash("/" + register + "/movements", movement).andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(1)));
        UUID movementId = UUID.fromString(moved.path("movementId").asText());
        cash("/" + register + "/movements", movement).andExpect(status().isOk())
                .andExpect(jsonPath("$.movementId").value(movementId.toString())).andExpect(jsonPath("$.revision").value(1));
        Map<String, Object> changedMovement = new HashMap<>(movement);
        changedMovement.put("amountPen", new BigDecimal("51.00"));
        cash("/" + register + "/movements", changedMovement).andExpect(status().isConflict());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM cash_movements WHERE cash_register_id=?", Integer.class, register));
        assertEquals(new BigDecimal("50.00"), jdbc.queryForObject("SELECT SUM(amount_pen) FROM cash_movements WHERE cash_register_id=? AND movement_type='INGRESO' AND payment_method='EFECTIVO' AND source_module='CAJA_MANUAL'", BigDecimal.class, register));
        assertEquals(new BigDecimal("250.00"), jdbc.queryForObject("SELECT expected_closing_pen FROM cash_registers WHERE id=?", BigDecimal.class, register));
        assertEquals(1, jdbc.queryForObject("SELECT revision FROM cash_registers WHERE id=?", Integer.class, register));
        assertEquals(movementId, jdbc.queryForObject("SELECT movement_id FROM cash_operation_commands WHERE actor_account_id=? AND request_id=?", UUID.class, actor, movementRequest));

        UUID closeRequest = UUID.randomUUID();
        Map<String, Object> closing = Map.of("requestId", closeRequest, "expectedRevision", 1,
                "declaredCashPen", new BigDecimal("250.00"), "reason", "Arqueo sintético QA");
        cash("/" + register + "/close", closing).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CERRADA")).andExpect(jsonPath("$.revision").value(2));
        cash("/" + register + "/close", closing).andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(2));
        assertEquals("CERRADA", jdbc.queryForObject("SELECT status FROM cash_registers WHERE id=?", String.class, register));
        assertEquals(new BigDecimal("250.00"), jdbc.queryForObject("SELECT declared_closing_pen FROM cash_registers WHERE id=?", BigDecimal.class, register));
        assertEquals(2, jdbc.queryForObject("SELECT revision FROM cash_registers WHERE id=?", Integer.class, register));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM cash_movements WHERE cash_register_id=?", Integer.class, register));
    }

    private Map<String, Object> loyaltyCommand(UUID request, int revision, String action, String reason) {
        Map<String, Object> command = new HashMap<>();
        command.put("requestId", request);
        command.put("expectedRevision", revision);
        command.put("action", action);
        command.put("reason", reason);
        command.put("reference", "Evidencia sintética QA");
        command.put("confirmed", true);
        command.put("policyVersion", "LOYALTY_V1");
        command.put("expectedClientId", client);
        command.put("expectedOrganizationId", organization);
        command.put("expectedBranchId", branch);
        return command;
    }

    private ResultActions loyalty(Map<String, Object> command) throws Exception {
        return mvc.perform(post("/api/v1/loyalty/clients/{client}/commands", client)
                .param("organizationId", organization.toString()).param("branchId", branch.toString())
                .with(staff()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(command)));
    }

    @Test
    void loyaltyRequiresConsentAndAddsThirtyPointsOnceAcrossTheGoldThreshold() throws Exception {
        // Historical balance remains available while enrollment is off; consent is a separate command.
        jdbc.update("INSERT INTO loyalty_balances(client_id,enrolled,points_balance,lifetime_points,tier_level,revision) VALUES(?,false,480,480,'BRONCE',0)", client);
        Map<String, Object> withoutConsent = loyaltyCommand(UUID.randomUUID(), 0, "POINTS", "Ajuste previo a consentimiento");
        withoutConsent.put("pointsDelta", 30);
        loyalty(withoutConsent).andExpect(status().isConflict());
        assertFalse(Boolean.TRUE.equals(jdbc.queryForObject("SELECT enrolled FROM loyalty_balances WHERE client_id=?", Boolean.class, client)));
        assertEquals(480, jdbc.queryForObject("SELECT points_balance FROM loyalty_balances WHERE client_id=?", Integer.class, client));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM loyalty_transactions WHERE client_id=?", Integer.class, client));

        Map<String, Object> enrollment = loyaltyCommand(UUID.randomUUID(), 0, "ENROLL", "Consentimiento voluntario QA");
        enrollment.put("enrolled", true);
        loyalty(enrollment).andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(1));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM loyalty_enrollment_events WHERE client_id=? AND organization_id=? AND branch_id=? AND actor_account_id=? AND enrolled=true AND source='STAFF_DECLARED' AND policy_version='LOYALTY_V1' AND revision=1", Integer.class, client, organization, branch, actor));

        UUID pointsRequest = UUID.randomUUID();
        Map<String, Object> points = loyaltyCommand(pointsRequest, 1, "POINTS", "Bono sintético mensual QA");
        points.put("pointsDelta", 30);
        loyalty(points).andExpect(status().isOk()).andExpect(jsonPath("$.requestId").value(pointsRequest.toString()))
                .andExpect(jsonPath("$.revision").value(2));
        loyalty(points).andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(2));
        Map<String, Object> changedPoints = new HashMap<>(points);
        changedPoints.put("pointsDelta", 31);
        loyalty(changedPoints).andExpect(status().isConflict());

        assertEquals(510, jdbc.queryForObject("SELECT points_balance FROM loyalty_balances WHERE client_id=?", Integer.class, client));
        assertEquals(510, jdbc.queryForObject("SELECT lifetime_points FROM loyalty_balances WHERE client_id=?", Integer.class, client));
        assertEquals("ORO", jdbc.queryForObject("SELECT tier_level FROM loyalty_balances WHERE client_id=?", String.class, client));
        assertEquals(2, jdbc.queryForObject("SELECT revision FROM loyalty_balances WHERE client_id=?", Integer.class, client));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM loyalty_transactions WHERE client_id=?", Integer.class, client));
        assertEquals(30, jdbc.queryForObject("SELECT SUM(points_delta) FROM loyalty_transactions WHERE client_id=?", Integer.class, client));
        UUID transaction = jdbc.queryForObject("SELECT id FROM loyalty_transactions WHERE client_id=? AND actor_email=?", UUID.class, client, actorEmail);
        assertEquals(transaction, jdbc.queryForObject("SELECT transaction_id FROM loyalty_commands WHERE actor_account_id=? AND request_id=? AND result_revision=2", UUID.class, actor, pointsRequest));
        mvc.perform(get("/api/v1/loyalty/clients/{client}", client).param("organizationId", organization.toString())
                .param("branchId", branch.toString()).with(staff())).andExpect(status().isOk())
                .andExpect(jsonPath("$.enrolled").value(true)).andExpect(jsonPath("$.pointsBalance").value(510))
                .andExpect(jsonPath("$.tierLevel").value("ORO")).andExpect(jsonPath("$.revision").value(2));
    }
}
