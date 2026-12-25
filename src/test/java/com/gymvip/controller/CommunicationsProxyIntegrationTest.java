package com.gymvip.controller;

import com.gymvip.dto.RegisterClientRequest;
import com.gymvip.integration.CommsServiceClient;
import com.gymvip.service.MemberWorkspaceService;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.UUID;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@org.springframework.context.annotation.Import(com.gymvip.support.IsolatedPostgresTestConfiguration.class)
@org.springframework.test.context.TestPropertySource(properties={"spring.config.import=","app.seed.dev-defaults-enabled=false"})
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@WithMockUser(username = "admin@vipcenterfit.pe", roles = "RECEPCION")
class CommunicationsProxyIntegrationTest {
    @Autowired org.springframework.context.ApplicationContext staffFixtureContext;
    @org.junit.jupiter.api.BeforeEach void assignedStaffFixture() {
        com.gymvip.support.IsolatedStaffFixtures.ensure(staffFixtureContext);
    }


    private static final String PATH = "/api/v1/communications";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired MemberWorkspaceService members;
    @MockitoBean CommsServiceClient communications;

    @Test
    void filtersAndMasksFallbackWhenProviderIsUnavailable() throws Exception {
        String name = "Qa" + UUID.randomUUID().toString().substring(0, 8)
                .chars().mapToObj(value -> String.valueOf((char) ('a' + value % 26)))
                .collect(java.util.stream.Collectors.joining());
        var profile = new RegisterClientRequest(name, "Prueba", LocalDate.of(1990, 1, 1), "PE", "DNI",
                String.valueOf(java.util.concurrent.ThreadLocalRandom.current().nextInt(10000000, 99999999)),
                "987654321", null);
        UUID client = members.register(new MemberWorkspaceService.Registration(profile, "", false),
                "admin@vipcenterfit.pe").client().id();
        // A dispatch fixture needs an assigned branch; unassigned members are not tenant history.
        jdbc.update("UPDATE clients SET branch_id=? WHERE id=?",
                com.gymvip.security.TenantScopeResolver.DEFAULT_BRANCH_ID, client);
        for (String state : new String[]{"FALLIDO", "ENTREGADO"}) {
            insertDispatch(client, state, TenantScopeResolver.DEFAULT_ORG_ID, TenantScopeResolver.DEFAULT_BRANCH_ID, "***321");
        }

        mvc.perform(get(PATH).param("status", "FALLIDO").param("channel", "WHATSAPP")
                        .param("search", name).param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].status").value("FALLIDO"))
                .andExpect(jsonPath("$.content[0].recipientMasked").value("***321"))
                .andExpect(jsonPath("$.content[0].errorMessage").value("No se pudo confirmar el envío."));
        mvc.perform(get(PATH).param("status", "inventado")).andExpect(status().isBadRequest());
        mvc.perform(get(PATH).with(user("socio").roles("CLIENTE"))).andExpect(status().isForbidden());
    }

    @Test
    void historyAndRetryOwnershipStayAtDispatchScopeWhenTheMemberMoves() throws Exception {
        String name = "QaSynthetic";
        var profile = new RegisterClientRequest(name, "Traslado", LocalDate.of(1990, 1, 1), "PE", "DNI",
                String.valueOf(java.util.concurrent.ThreadLocalRandom.current().nextInt(10000000, 99999999)),
                "987654321", null);
        UUID client = members.register(new MemberWorkspaceService.Registration(profile, "", false),
                "admin@vipcenterfit.pe").client().id();
        UUID originalBranch = TenantScopeResolver.DEFAULT_BRANCH_ID;
        UUID originalOrg = TenantScopeResolver.DEFAULT_ORG_ID;
        jdbc.update("UPDATE clients SET branch_id=? WHERE id=?", originalBranch, client);
        UUID movedOrg = insertCompany();
        UUID siblingBranch = insertBranch(originalOrg);
        UUID movedBranch = insertBranch(movedOrg);
        var sibling = registerOperator(originalOrg, siblingBranch);
        var moved = registerOperator(movedOrg, movedBranch);

        UUID scoped = insertDispatch(client, "FALLIDO", originalOrg, originalBranch, "***321");
        UUID legacy = insertDispatch(client, "FALLIDO", null, null, null);
        jdbc.update("UPDATE clients SET branch_id=?, phone='900000444' WHERE id=?", movedBranch, client);

        mvc.perform(get(PATH).param("status", "FALLIDO").param("search", "Socio").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(scoped.toString()))
                .andExpect(jsonPath("$.content[0].clientName").value("Socio"))
                .andExpect(jsonPath("$.content[0].recipientMasked").value("***321"));
        mvc.perform(get(PATH).param("search", name))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        for (String operator : new String[]{sibling, moved}) {
            mvc.perform(get(PATH).with(user(operator).roles("RECEPCION")))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
            mvc.perform(post(PATH + "/" + scoped + "/retry").with(user(operator).roles("RECEPCION")))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(post(PATH + "/" + scoped + "/retry")).andExpect(status().isConflict());
        mvc.perform(post(PATH + "/" + legacy + "/retry")).andExpect(status().isForbidden());
        verifyNoInteractions(communications);
    }

    private UUID insertDispatch(UUID client, String state, UUID organization, UUID branch, String mask) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO sent_reminder_dispatches (
                    id, idempotency_key, client_id, period_id, channel, rule_type, target_date, status,
                    error_message, dispatch_organization_id, dispatch_branch_id, recipient_masked)
                VALUES (?, ?, ?, ?, 'WHATSAPP', 'ANTICIPATION_7', CURRENT_DATE, ?, 'detalle interno', ?, ?, ?)
                """, id, id.toString(), client, UUID.randomUUID(), state, organization, branch, mask);
        return id;
    }

    private UUID insertCompany() {
        var id = UUID.randomUUID();
        jdbc.update("INSERT INTO organizations(id, code, name, is_published) VALUES (?, ?, 'QA Historial', false)",
                id, id.toString());
        return id;
    }

    private UUID insertBranch(UUID organization) {
        var id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO branches(id, organization_id, code, name, status, is_published)
                VALUES (?, ?, ?, 'QA Historial', 'ACTIVO', false)
                """, id, organization, id.toString());
        return id;
    }

    private String registerOperator(UUID organization, UUID branch) {
        var id = UUID.randomUUID();
        String email = id + "@example.test";
        jdbc.update("""
                INSERT INTO accounts(id, email, password_hash, organization_id, primary_branch_id, status, must_change_password)
                VALUES (?, ?, 'unused-synthetic', ?, ?, 'ACTIVO', false)
                """, id, email, organization, branch);
        jdbc.update("INSERT INTO account_roles(account_id, role_id) VALUES (?, 'RECEPCION')", id);
        return email;
    }
}
