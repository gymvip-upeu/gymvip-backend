package com.gymvip.security;

import com.gymvip.entity.Client;
import com.gymvip.repository.ClientRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Executes the JPA and JDBC tenant predicates against PostgreSQL in CI. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class IndividualClientReadScopeIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ClientRepository clients;
    UUID company, other, first, second, foreign;
    Client local, sibling, outsider;

    @BeforeEach void fixtures() {
        company = company(); other = company();
        first = branch(company); second = branch(company); foreign = branch(other);
        local = client(first); sibling = client(second); outsider = client(foreign);
    }

    @Test void corporateRolesCannotReadAnotherCompanyByIdCodeOrCoverage() throws Exception {
        for (String role : List.of("ADMIN_EMPRESA", "GERENTE_GENERAL", "AUDITOR_EMPRESA")) {
            String actor = account(company, first, role);
            for (String path : paths(local)) mvc.perform(get(path).with(user(actor).roles(role))).andExpect(status().isOk());
            for (String path : paths(sibling)) mvc.perform(get(path).with(user(actor).roles(role))).andExpect(status().isOk());
            for (String path : paths(outsider)) {
                mvc.perform(get(path).with(user(actor).roles(role))).andExpect(status().isNotFound());
                mvc.perform(get(path).param("organizationId", other.toString()).with(user(actor).roles(role)))
                        .andExpect(status().isForbidden());
            }
        }
    }

    @Test void branchDirectoryMayBeEmptyWithoutGrantingAccessToOtherBranches() throws Exception {
        String manager=account(company,first,"GERENTE_SEDE");
        mvc.perform(get("/api/v1/clients").with(user(manager).roles("GERENTE_SEDE")))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.totalElements").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.content[0].id").value(local.getId().toString()));
        String empty=account(company,branch(company),"GERENTE_SEDE");
        mvc.perform(get("/api/v1/clients").with(user(empty).roles("GERENTE_SEDE")))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.totalElements").value(0))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.content").isEmpty());
        mvc.perform(get("/api/v1/clients").param("branchId",first.toString()).with(user(empty).roles("GERENTE_SEDE")))
                .andExpect(status().isForbidden());
    }

    @Test void branchRolesCannotReadOrSelectAnotherBranch() throws Exception {
        for (String role : List.of("GERENTE_SEDE", "RECEPCION")) {
            String actor = account(company, first, role);
            for (String path : paths(local)) mvc.perform(get(path).with(user(actor).roles(role))).andExpect(status().isOk());
            for (Client denied : List.of(sibling, outsider)) for (String path : paths(denied)) {
                mvc.perform(get(path).with(user(actor).roles(role))).andExpect(status().isNotFound());
                mvc.perform(get(path).param("branchId", second.toString()).with(user(actor).roles(role)))
                        .andExpect(status().isForbidden());
            }
        }
    }

    @Test void platformMustSelectCompanyAndCannotMixCompanyWithForeignBranch() throws Exception {
        String actor = account(company, first, "SUPER_ADMIN");
        for (String path : paths(outsider)) {
            mvc.perform(get(path).with(user(actor).roles("SUPER_ADMIN"))).andExpect(status().isBadRequest());
            mvc.perform(get(path).param("organizationId", other.toString()).with(user(actor).roles("SUPER_ADMIN")))
                    .andExpect(status().isOk());
            mvc.perform(get(path).param("organizationId", company.toString()).with(user(actor).roles("SUPER_ADMIN")))
                    .andExpect(status().isNotFound());
            mvc.perform(get(path).param("organizationId", company.toString()).param("branchId", foreign.toString())
                    .with(user(actor).roles("SUPER_ADMIN"))).andExpect(status().isForbidden());
        }
        for (String path : paths(sibling)) mvc.perform(get(path).param("organizationId", company.toString())
                .param("branchId", first.toString()).with(user(actor).roles("SUPER_ADMIN"))).andExpect(status().isNotFound());
    }

    @Test void memberAndNonOperationalRolesCannotUseIndividualOperationalReads() throws Exception {
        for (String role : List.of("CLIENTE", "ENTRENADOR", "SOPORTE_PLATAFORMA")) {
            String actor = account(company, first, role);
            for (String path : paths(local)) mvc.perform(get(path).with(user(actor).roles(role))).andExpect(status().isForbidden());
        }
        String mixed = account(company, first, "ADMIN_EMPRESA");
        for (String path : paths(local)) mvc.perform(get(path).with(user(mixed).roles("ADMIN_EMPRESA", "CLIENTE")))
                .andExpect(status().isForbidden());
    }

    @Test void editingAndAuditHistoryRespectCompanyAndAssignedBranch() throws Exception {
        for (String role : List.of("ADMIN_EMPRESA", "GERENTE_GENERAL", "GERENTE_SEDE", "RECEPCION")) {
            String actor = account(company, first, role);
            String body = "{\"firstName\":\"Socio\",\"lastName\":\"Scope\",\"countryCode\":\"PE\",\"documentType\":\"DNI\",\"documentNumber\":\"12345678\",\"version\":0}";
            mvc.perform(put("/api/v1/clients/" + outsider.getId()).with(user(actor).roles(role))
                    .contentType("application/json").content(body)).andExpect(status().isNotFound());
            if (List.of("GERENTE_SEDE", "RECEPCION").contains(role)) mvc.perform(put("/api/v1/clients/" + sibling.getId())
                    .with(user(actor).roles(role)).contentType("application/json").content(body)).andExpect(status().isNotFound());
        }
        for (String role : List.of("ADMIN_EMPRESA", "GERENTE_GENERAL", "GERENTE_SEDE", "AUDITOR_EMPRESA")) {
            String actor = account(company, first, role);
            mvc.perform(get("/api/v1/clients/" + local.getId() + "/changes").with(user(actor).roles(role))).andExpect(status().isOk());
            mvc.perform(get("/api/v1/clients/" + outsider.getId() + "/changes").with(user(actor).roles(role))).andExpect(status().isNotFound());
            if ("GERENTE_SEDE".equals(role)) mvc.perform(get("/api/v1/clients/" + sibling.getId() + "/changes")
                    .with(user(actor).roles(role))).andExpect(status().isNotFound());
        }
    }

    @Test void paymentCreationRejectsAnotherCompanyBeforeCallingTheProvider() throws Exception {
        String actor = account(company, first, "ADMIN_EMPRESA");
        String body = "{\"clientId\":\"" + outsider.getId() + "\",\"planId\":\"" + UUID.randomUUID() + "\",\"operation\":\"ENROLL\"}";
        mvc.perform(post("/api/v1/memberships/payment-links").with(user(actor).roles("ADMIN_EMPRESA"))
                .contentType("application/json").content(body)).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/memberships/payment-links").param("organizationId", other.toString())
                .with(user(actor).roles("ADMIN_EMPRESA")).contentType("application/json").content(body)).andExpect(status().isForbidden());
    }

    @Test void paymentStatusChecksScopeBeforeExpiringAnUnrelatedLink() throws Exception {
        UUID foreignLink = paymentLink(outsider), siblingLink = paymentLink(sibling), ownLink = paymentLink(local);
        for (String role : List.of("ADMIN_EMPRESA", "GERENTE_GENERAL", "AUDITOR_EMPRESA", "CONTADOR", "GERENTE_SEDE", "RECEPCION", "CAJERO")) {
            String actor = account(company, first, role);
            mvc.perform(get("/api/v1/memberships/payment-links/" + foreignLink).with(user(actor).roles(role))).andExpect(status().isNotFound());
            if (List.of("GERENTE_SEDE", "RECEPCION", "CAJERO").contains(role)) mvc.perform(get("/api/v1/memberships/payment-links/" + siblingLink)
                    .with(user(actor).roles(role))).andExpect(status().isNotFound());
            mvc.perform(get("/api/v1/memberships/payment-links/" + ownLink).with(user(actor).roles(role))).andExpect(status().isOk());
        }
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM membership_payment_links WHERE id=?", String.class, foreignLink));
        String platform = account(company, first, "SUPER_ADMIN");
        mvc.perform(get("/api/v1/memberships/payment-links/" + foreignLink).with(user(platform).roles("SUPER_ADMIN"))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/memberships/payment-links/" + foreignLink).param("organizationId", other.toString())
                .with(user(platform).roles("SUPER_ADMIN"))).andExpect(status().isOk());
    }

    @Test void clientsAndReadOnlyRolesCannotMutateAnotherMembersFinancialOrPersonalRecords() throws Exception {
        String input = "{\"firstName\":\"Socio\",\"lastName\":\"Scope\",\"countryCode\":\"PE\",\"documentType\":\"DNI\",\"documentNumber\":\"12345678\",\"version\":0}";
        String payment = "{\"clientId\":\"" + local.getId() + "\",\"planId\":\"" + UUID.randomUUID() + "\",\"operation\":\"ENROLL\"}";
        for (String role : List.of("CLIENTE", "ENTRENADOR", "SOPORTE_PLATAFORMA", "AUDITOR_EMPRESA", "CONTADOR")) {
            String actor = account(company, first, role);
            mvc.perform(put("/api/v1/clients/" + local.getId()).with(user(actor).roles(role))
                    .contentType("application/json").content(input)).andExpect(status().isForbidden());
            mvc.perform(post("/api/v1/memberships/payment-links").with(user(actor).roles(role))
                    .contentType("application/json").content(payment)).andExpect(status().isForbidden());
            if (List.of("CLIENTE", "ENTRENADOR", "SOPORTE_PLATAFORMA").contains(role)) {
                mvc.perform(get("/api/v1/clients/" + local.getId() + "/changes").with(user(actor).roles(role))).andExpect(status().isForbidden());
                mvc.perform(get("/api/v1/memberships/payment-links/" + UUID.randomUUID()).with(user(actor).roles(role))).andExpect(status().isForbidden());
            }
        }
    }

    @Test void legacyPaymentWithoutClientBranchUsesTheDefaultOperationalBranch() throws Exception {
        UUID org = TenantScopeResolver.DEFAULT_ORG_ID, branch = TenantScopeResolver.DEFAULT_BRANCH_ID;
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,?) ON CONFLICT (id) DO NOTHING", org, org.toString(), "Legacy scope company");
        jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,?) ON CONFLICT (id) DO NOTHING", branch, org, branch.toString(), "Legacy scope branch");
        UUID link = paymentLink(client(null));
        String legacy = account(org, branch, "RECEPCION"), foreignActor = account(other, foreign, "ADMIN_EMPRESA");
        mvc.perform(get("/api/v1/memberships/payment-links/" + link).with(user(foreignActor).roles("ADMIN_EMPRESA"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/memberships/payment-links/" + link).with(user(legacy).roles("RECEPCION"))).andExpect(status().isOk());
    }

    @Test void foreignAccountWithoutAnyBranchCannotFallBackIntoTheDefaultCompany() throws Exception {
        UUID org = TenantScopeResolver.DEFAULT_ORG_ID, branch = TenantScopeResolver.DEFAULT_BRANCH_ID;
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,?) ON CONFLICT (id) DO NOTHING", org, org.toString(), "Legacy scope company");
        jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,?) ON CONFLICT (id) DO NOTHING", branch, org, branch.toString(), "Legacy scope branch");
        String member = account(other, null, "CLIENTE");
        UUID memberId = jdbc.queryForObject("SELECT id FROM accounts WHERE email=?", UUID.class, member);
        Client noBranch = client(null); noBranch.setAccountId(memberId); clients.saveAndFlush(noBranch);
        UUID link = paymentLink(noBranch);
        String legacy = account(org, branch, "RECEPCION");
        mvc.perform(get("/api/v1/memberships/payment-links/" + link).with(user(legacy).roles("RECEPCION"))).andExpect(status().isNotFound());
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM membership_payment_links WHERE id=?", String.class, link));
    }

    @Test void directoryPaymentRemainsInTheOriginalCompanyAfterClientMoves() throws Exception {
        UUID link = paymentLink(local), plan = UUID.randomUUID(), version = UUID.randomUUID();
        String member = account(other, foreign, "CLIENTE");
        UUID memberId = jdbc.queryForObject("SELECT id FROM accounts WHERE email=?", UUID.class, member);
        jdbc.update("INSERT INTO plans(id,organization_id,name,duration_days,price_pen) VALUES (?,?,?,30,100.00)", plan, company, "Historical " + plan);
        jdbc.update("INSERT INTO plan_versions(id,plan_id,version_number,name,duration_days,price_pen) VALUES (?,?,1,?,30,100.00)", version, plan, "Historical scope plan");
        jdbc.update("""
            INSERT INTO directory_membership_intents(id,account_id,request_id,branch_id,plan_id,plan_version_id,
                client_id,payment_link_id,terms_version,closed_at,closure_reason)
            VALUES (?,?,?,?,?,?,?,?, 'test-v1',CURRENT_TIMESTAMP,'EXPIRED')
            """, UUID.randomUUID(), memberId, UUID.randomUUID(), first, plan, version, local.getId(), link);
        local.setBranchId(foreign); local.setAccountId(memberId); clients.saveAndFlush(local);
        String original = account(company, first, "ADMIN_EMPRESA"), moved = account(other, foreign, "ADMIN_EMPRESA");
        mvc.perform(get("/api/v1/memberships/payment-links/" + link).with(user(moved).roles("ADMIN_EMPRESA"))).andExpect(status().isNotFound());
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM membership_payment_links WHERE id=?", String.class, link));
        mvc.perform(get("/api/v1/memberships/payment-links/" + link).with(user(original).roles("ADMIN_EMPRESA"))).andExpect(status().isOk());
    }

    private List<String> paths(Client client) {
        return List.of("/api/v1/clients/" + client.getId(), "/api/v1/clients/code/" + client.getMemberCode(),
                "/api/v1/coverage/clients/" + client.getId());
    }
    private UUID company() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,?)", id, id.toString(), "Scope test company");
        return id;
    }
    private UUID branch(UUID organization) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,?)", id, organization, id.toString(), "Scope test branch");
        return id;
    }
    private Client client(UUID branch) {
        Client client = new Client(UUID.randomUUID(), "SC-" + UUID.randomUUID().toString().substring(0, 20),
                "Socio", "Scope", LocalDate.of(1990, 1, 1), null, null, "ACTIVO");
        client.setBranchId(branch);
        return clients.saveAndFlush(client);
    }
    private UUID paymentLink(Client client) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO membership_payment_links(id,client_id,plan_id,operation,amount_pen,provider_url,created_by_email,status,expires_at_utc)
            VALUES (?,?,?,'ENROLL',100.00,'https://culqi.com/test','scope@example.test','PENDING',CURRENT_TIMESTAMP-INTERVAL '1 day')
            """, id, client.getId(), UUID.randomUUID());
        return id;
    }
    private String account(UUID organization, UUID branch, String role) {
        UUID id = UUID.randomUUID(); String email = id + "@example.test";
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id) VALUES (?,?,?,?,?)",
                id, email, "unused-test-hash", organization, branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)", id, role);
        return email;
    }
}
