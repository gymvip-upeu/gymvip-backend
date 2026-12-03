package com.gymvip.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Synthetic PostgreSQL fixtures only: exports never invoke delivery providers. */
@SpringBootTest @AutoConfigureMockMvc @Transactional
class DataExportIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager entities;
    private static final String URL="/api/v1/data-export/members";

    @Test void authorizedRolesExportOnlyTheirRealCompanyOrBranchAndMinimizeColumns() throws Exception {
        UUID org=company(), own=branch(org), sibling=branch(org), other=company(), foreign=branch(other);
        member(own,"Local");member(sibling,"Sibling");member(foreign,"Foreign");
        for(String role:List.of("ADMIN_EMPRESA","ADMIN","GERENTE_GENERAL","GERENTE","GERENTE_SEDE")) {
            String actor=account(org,own,role);
            String kind=role.equals("GERENTE_SEDE")?"SEDE":"EMPRESA";
            JsonNode page=page(actor,role,kind,org,kind.equals("SEDE")?own:null,0,100);
            assertEquals(kind.equals("SEDE")?1:2,page.get("totalElements").asInt());
            for(JsonNode row:page.get("items")) {
                assertNotEquals("Foreign",row.get("firstName").asText());
                Set<String> fields=new HashSet<>();row.fieldNames().forEachRemaining(fields::add);
                assertEquals(Set.of("memberCode","firstName","lastName","status","organizationCode","organizationName","branchCode","branchName"),fields);
            }
            mvc.perform(get(URL).with(user(actor).roles(role)).param("scope","EMPRESA").param("organizationId",other.toString())).andExpect(status().isForbidden());
            mvc.perform(get(URL).with(user(actor).roles(role)).param("scope","SEDE").param("organizationId",org.toString()).param("branchId",foreign.toString())).andExpect(status().isForbidden());
            mvc.perform(get(URL).with(user(actor).roles(role)).param("scope","GLOBAL_MULTIEMPRESA")).andExpect(status().isForbidden());
            if(role.equals("GERENTE_SEDE")) {
                mvc.perform(get(URL).with(user(actor).roles(role)).param("scope","SEDE").param("organizationId",org.toString()).param("branchId",sibling.toString())).andExpect(status().isForbidden());
                mvc.perform(get(URL).with(user(actor).roles(role)).param("scope","EMPRESA").param("organizationId",org.toString())).andExpect(status().isForbidden());
            }
            entities.flush();
            assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE actor_email=? AND action='EXPORT_MEMBERS_PAGE'",Integer.class,actor));
        }
    }

    @Test void platformRequiresExplicitScopeAndSupportsGlobalCompanyAndBranchWithoutDefaults() throws Exception {
        UUID org=company(),site=branch(org),other=company(),foreign=branch(other);
        member(site,"Local");member(foreign,"Foreign");String actor=account(org,site,"SUPER_ADMIN");
        JsonNode all=page(actor,"SUPER_ADMIN","GLOBAL_MULTIEMPRESA",null,null,0,200);
        assertTrue(all.get("totalElements").asLong()>=2);
        assertEquals(1,page(actor,"SUPER_ADMIN","EMPRESA",other,null,0,100).get("totalElements").asInt());
        assertEquals("Foreign",page(actor,"SUPER_ADMIN","SEDE",other,foreign,0,100).get("items").get(0).get("firstName").asText());
        mvc.perform(get(URL).with(user(actor).roles("SUPER_ADMIN"))).andExpect(status().isBadRequest());
        mvc.perform(get(URL).with(user(actor).roles("SUPER_ADMIN")).param("scope","EMPRESA")).andExpect(status().isBadRequest());
        mvc.perform(get(URL).with(user(actor).roles("SUPER_ADMIN")).param("scope","GLOBAL_MULTIEMPRESA").param("organizationId",org.toString())).andExpect(status().isBadRequest());
    }

    @Test void excludedRolesInactiveAccountsAndInactiveOrMismatchedSelectionsCannotExport() throws Exception {
        UUID org=company(),site=branch(org);
        for(String role:List.of("RECEPCION","CAJERO","INVENTARIO","COMPRAS","ENTRENADOR","AUDITOR_EMPRESA","AUDITOR","CONTADOR","SOPORTE_PLATAFORMA","CLIENTE","RECURSOS_HUMANOS")) {
            String actor=account(org,site,role);
            mvc.perform(get(URL).with(user(actor).roles(role)).param("scope","SEDE").param("organizationId",org.toString()).param("branchId",site.toString())).andExpect(status().isForbidden());
        }
        String admin=account(org,site,"ADMIN_EMPRESA");
        jdbc.update("UPDATE accounts SET status='INACTIVO' WHERE email=?",admin);
        mvc.perform(get(URL).with(user(admin).roles("ADMIN_EMPRESA")).param("scope","EMPRESA").param("organizationId",org.toString())).andExpect(status().isForbidden());
        String platform=account(org,site,"SUPER_ADMIN");
        jdbc.update("UPDATE branches SET status='INACTIVO' WHERE id=?",site);
        mvc.perform(get(URL).with(user(platform).roles("SUPER_ADMIN")).param("scope","SEDE").param("organizationId",org.toString()).param("branchId",site.toString())).andExpect(status().isForbidden());
    }

    @Test void legacyManagerDerivesCompanyFromAssignedBranchAndNeverInventsOne() throws Exception {
        UUID org=company(),site=branch(org);member(site,"Legacy");
        String actor=account(null,site,"GERENTE_SEDE");
        assertEquals(1,page(actor,"GERENTE_SEDE","SEDE",null,null,0,100).get("totalElements").asInt());
        String missing=account(null,null,"GERENTE_SEDE");
        mvc.perform(get(URL).with(user(missing).roles("GERENTE_SEDE")).param("scope","SEDE")).andExpect(status().isForbidden());
    }

    @Test void pagesAreStableBoundedAndAuditedWithoutPrivateContents() throws Exception {
        UUID org=company(),site=branch(org);String actor=account(org,site,"ADMIN_EMPRESA");
        jdbc.update("INSERT INTO clients(id,branch_id,member_code,first_name,last_name,birth_date) SELECT gen_random_uuid(),?,? || n,'Synthetic','Export',DATE '1990-01-01' FROM generate_series(1,10002) n",site,"Q"+UUID.randomUUID().toString().substring(0,8));
        JsonNode first=page(actor,"ADMIN_EMPRESA","EMPRESA",org,null,0,200);
        JsonNode last=page(actor,"ADMIN_EMPRESA","EMPRESA",org,null,49,200);
        assertEquals(10002,first.get("totalElements").asInt());assertEquals(50,first.get("totalPages").asInt());
        assertTrue(first.get("capped").asBoolean());assertTrue(first.get("hasNext").asBoolean());
        assertFalse(last.get("hasNext").asBoolean());assertEquals(200,last.get("items").size());
        assertNotEquals(first.get("items").get(0),last.get("items").get(0));
        for(String[] invalid:new String[][]{{"-1","100"},{"0","201"},{"50","200"},{"2147483647","200"}})
            mvc.perform(get(URL).with(user(actor).roles("ADMIN_EMPRESA")).param("scope","EMPRESA").param("organizationId",org.toString()).param("page",invalid[0]).param("size",invalid[1])).andExpect(status().isBadRequest());
        entities.flush();
        var audit=jdbc.queryForList("SELECT details FROM audit_events WHERE actor_email=? AND action='EXPORT_MEMBERS_PAGE'",String.class,actor);
        assertEquals(2,audit.size());assertTrue(audit.stream().noneMatch(value->value.contains("Synthetic")||value.contains("@")));
    }

    private JsonNode page(String actor,String role,String scope,UUID org,UUID site,int page,int size)throws Exception {
        var request=get(URL).with(user(actor).roles(role)).param("scope",scope).param("page",String.valueOf(page)).param("size",String.valueOf(size));
        if(org!=null)request.param("organizationId",org.toString());if(site!=null)request.param("branchId",site.toString());
        return json.readTree(mvc.perform(request).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andReturn().getResponse().getContentAsString());
    }
    private UUID company(){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO organizations(id,code,name) VALUES(?,?,?)",id,"E"+id.toString().substring(0,8),"Synthetic company");return id;}
    private UUID branch(UUID org){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES(?,?,?,?)",id,org,"S"+id.toString().substring(0,8),"Synthetic branch");return id;}
    private String account(UUID org,UUID site,String role){UUID id=UUID.randomUUID();String email=id+"@example.test";jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id) VALUES(?,?,?,?,?)",id,email,"unused",org,site);jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)",id,role);return email;}
    private void member(UUID site,String name){jdbc.update("INSERT INTO clients(id,branch_id,member_code,first_name,last_name,birth_date,email,phone,notes) VALUES(?,?,?,?,?,DATE '1990-01-01',?,?,?)",UUID.randomUUID(),site,"M"+UUID.randomUUID().toString().substring(0,8),name,"Synthetic","private@example.test","5550000","Private notes");}
}
