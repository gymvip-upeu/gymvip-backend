package com.gymvip.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.security.PermissionCatalog;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** PostgreSQL isolation tests with synthetic data. No provider or external delivery. */
@SpringBootTest @AutoConfigureMockMvc @Transactional
class DataExportDomainsIntegrationTest {
    @Autowired MockMvc mvc;@Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;
    @Autowired AccountService staffDirectory;
    @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager entities;
    @Test void canonicalAndHistoricalManagersExportOnlyTheirCompanyOrAssignedBranch() throws Exception {
        UUID org=company(),site=branch(org),sibling=branch(org),other=company(),foreign=branch(other);
        account(org,site,"ENTRENADOR","Local");account(org,sibling,"ENTRENADOR","Sibling");account(other,foreign,"ENTRENADOR","Foreign");
        product(site,"Local product",9);product(sibling,"Sibling product",4);product(foreign,"Foreign product",17);
        for(String role:List.of("ADMIN_EMPRESA","ADMIN","GERENTE_GENERAL","GERENTE","GERENTE_SEDE")) {
            String actor=account(org,site,role,"Operator");String scope=role.equals("GERENTE_SEDE")?"SEDE":"EMPRESA";
            for(String domain:List.of("staff","inventory")) {
                JsonNode page=read(domain,actor,role,scope,org,scope.equals("SEDE")?site:null);
                assertFalse(page.get("items").isEmpty());
                for(JsonNode row:page.get("items")) {
                    String label=row.path(domain.equals("staff")?"firstName":"name").asText();
                    assertFalse(label.startsWith("Foreign"));
                    if(scope.equals("SEDE"))assertFalse(label.startsWith("Sibling"));
                }
                mvc.perform(request(domain,actor,role,"SEDE",org,foreign)).andExpect(status().isForbidden());
                mvc.perform(request(domain,actor,role,"EMPRESA",other,null)).andExpect(status().isForbidden());
                if(role.equals("GERENTE_SEDE")) {
                    mvc.perform(request(domain,actor,role,"SEDE",org,sibling)).andExpect(status().isForbidden());
                    mvc.perform(request(domain,actor,role,"EMPRESA",org,null)).andExpect(status().isForbidden());
                }
            }
        }
    }
    @Test void staffMinimizesColumnsCanonicalizesAliasesAndExcludesPlatformAndMemberAccounts()throws Exception {
        UUID org=company(),site=branch(org),other=company(),foreign=branch(other);
        String actor=account(org,site,"ADMIN_EMPRESA","Operator");
        account(org,site,"CLIENTE","Member");account(org,site,"SUPER_ADMIN","Platform");
        account(null,site,"GERENTE","Legacy");account(org,null,"GERENTE_GENERAL","Corporate");
        account(org,foreign,"ENTRENADOR","Mismatched");
        JsonNode page=read("staff",actor,"ADMIN_EMPRESA","EMPRESA",org,null);
        assertEquals(3,page.get("totalElements").asInt());
        for(JsonNode row:page.get("items")) {
            assertEquals(Set.of("firstName","lastName","status","roles","organizationCode","organizationName","branchCode","branchName"),fields(row));
            assertFalse(Set.of("Platform","Member","Mismatched").contains(row.get("firstName").asText()));
            if(row.get("firstName").asText().equals("Legacy"))assertEquals("GERENTE_GENERAL",row.get("roles").get(0).asText());
            if(row.get("firstName").asText().equals("Corporate"))assertTrue(row.get("branchCode").isNull());
        }
        assertEquals(2,read("staff",actor,"ADMIN_EMPRESA","SEDE",org,site).get("totalElements").asInt());
        entities.flush();assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE actor_email=? AND action='EXPORT_STAFF_PAGE'",Integer.class,actor));
    }
    @Test void inventoryExportsCanonicalAvailabilityAndOnlyAllowedColumns()throws Exception {
        UUID org=company(),site=branch(org);String actor=account(org,site,"GERENTE_SEDE","Operator");
        product(site,"Synthetic product",9);
        product(null,"Historical product",37);
        JsonNode page=read("inventory",actor,"GERENTE_SEDE","SEDE",org,site);
        assertEquals(1,page.get("totalElements").asInt());
        JsonNode row=page.get("items").get(0);
        assertEquals(9,row.get("stockAvailable").asInt());assertEquals(5,row.get("minStockThreshold").asInt());
        assertEquals(Set.of("name","brand","category","presentation","stockAvailable","minStockThreshold","pricePen","organizationCode","organizationName","branchCode","branchName"),fields(row));
        entities.flush();assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE actor_email=? AND action='EXPORT_INVENTORY_PAGE'",Integer.class,actor));
    }
    @Test void domainAuthorityIsRequiredAndReadPermissionAloneDoesNotGrantExportRole()throws Exception {
        UUID org=company(),site=branch(org);String manager=account(org,site,"GERENTE_SEDE","Operator");
        for(String domain:List.of("staff","inventory")) {
            mvc.perform(get("/api/v1/data-export/"+domain).with(user(manager).roles("GERENTE_SEDE"))
                    .param("scope","SEDE").param("organizationId",org.toString()).param("branchId",site.toString())).andExpect(status().isForbidden());
            for(String role:List.of("RECEPCION","RECURSOS_HUMANOS","INVENTARIO","AUDITOR_EMPRESA","SOPORTE_PLATAFORMA","CLIENTE")) {
                String excluded=account(org,site,role,"Excluded");
                mvc.perform(request(domain,excluded,role,"SEDE",org,site)).andExpect(status().isForbidden());
            }
        }
    }
    @Test void platformCanSelectGlobalOrForeignCompanyAndLegacyManagerRetainsRealBranchOnly()throws Exception {
        UUID org=company(),site=branch(org),other=company(),foreign=branch(other);
        account(other,foreign,"ENTRENADOR","Foreign");product(foreign,"Foreign product",3);
        String platform=account(org,site,"SUPER_ADMIN","Platform");String legacy=account(null,site,"GERENTE_SEDE","Legacy");
        for(String domain:List.of("staff","inventory")) {
            assertTrue(read(domain,platform,"SUPER_ADMIN","GLOBAL_MULTIEMPRESA",null,null).get("totalElements").asLong()>0);
            assertEquals(1,read(domain,platform,"SUPER_ADMIN","EMPRESA",other,null).get("totalElements").asInt());
            read(domain,legacy,"GERENTE_SEDE","SEDE",null,null);
            mvc.perform(request(domain,legacy,"GERENTE_SEDE","SEDE",other,foreign)).andExpect(status().isForbidden());
            mvc.perform(request(domain,platform,"SUPER_ADMIN","GLOBAL_MULTIEMPRESA",org,null)).andExpect(status().isBadRequest());
        }
    }
    @Test void corporateAndBranchManagerMultiRoleCannotExportAnotherStaffBranch()throws Exception {
        UUID org=company(),site=branch(org),sibling=branch(org);
        String actor=account(org,site,"ADMIN_EMPRESA","Operator");
        UUID actorId=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,actor);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,'GERENTE_SEDE')",actorId);
        account(org,site,"ENTRENADOR","Local");account(org,sibling,"ENTRENADOR","Sibling");
        assertEquals(2,staffDirectory.listStaffAccounts(actor,org,null).size());
        mvc.perform(request("staff",actor,"ADMIN_EMPRESA","EMPRESA",org,null)).andExpect(status().isForbidden());
        mvc.perform(request("staff",actor,"ADMIN_EMPRESA","SEDE",org,sibling)).andExpect(status().isForbidden());
        JsonNode page=read("staff",actor,"ADMIN_EMPRESA","SEDE",org,null);
        assertEquals("SEDE",page.get("scope").asText());assertEquals(2,page.get("totalElements").asInt());
        for(JsonNode row:page.get("items"))assertNotEquals("Sibling",row.get("firstName").asText());
    }
    private Set<String> fields(JsonNode row){Set<String> values=new HashSet<>();row.fieldNames().forEachRemaining(values::add);return values;}
    private MockHttpServletRequestBuilder request(String domain,String actor,String role,String scope,UUID org,UUID site){
        var authorities=Stream.concat(Stream.of("ROLE_"+role),PermissionCatalog.resolvePermissions(Set.of(role)).stream()).map(SimpleGrantedAuthority::new).toList();
        var request=get("/api/v1/data-export/"+domain).with(user(actor).authorities(authorities.toArray(SimpleGrantedAuthority[]::new))).param("scope",scope);
        if(org!=null)request.param("organizationId",org.toString());if(site!=null)request.param("branchId",site.toString());return request;
    }
    private JsonNode read(String domain,String actor,String role,String scope,UUID org,UUID site)throws Exception{
        return json.readTree(mvc.perform(request(domain,actor,role,scope,org,site)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andReturn().getResponse().getContentAsString());
    }
    private UUID company(){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO organizations(id,code,name) VALUES(?,?,?)",id,"E"+id.toString().substring(0,8),"Synthetic company");return id;}
    private UUID branch(UUID org){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES(?,?,?,?)",id,org,"S"+id.toString().substring(0,8),"Synthetic branch");return id;}
    private String account(UUID org,UUID site,String role,String name){UUID id=UUID.randomUUID();String email=id+"@example.test";jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,first_name,last_name) VALUES(?,?,?,?,?,?,?)",id,email,"unused",org,site,name,"Synthetic");jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)",id,role);return email;}
    private void product(UUID site,String label,int stock){jdbc.update("INSERT INTO supplements(id,branch_id,name,brand,category,presentation,net_content,description,price_pen,availability,stock,min_stock,created_at_utc,updated_at_utc) VALUES(?,?,?,?,?,?,?,?,?,'DISPONIBLE',?,5,NOW(),NOW())",UUID.randomUUID(),site,label+" "+UUID.randomUUID(),"Synthetic","OTROS","Unidad","1 unidad","Synthetic fixture",10,stock);}
}
