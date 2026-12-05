package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.entity.Account;
import com.gymvip.model.DataImportPolicy;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.DataExportRepository;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DataExportDomainsTest {
    final UUID company=UUID.randomUUID(),site=UUID.randomUUID();
    final AccountRepository accounts=mock(AccountRepository.class);
    final TenantScopeResolver tenants=mock(TenantScopeResolver.class);
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final DataExportRepository repository=mock(DataExportRepository.class,call->{
        if(call.getMethod().getName().startsWith("count"))return 10002L;
        if(List.class.isAssignableFrom(call.getMethod().getReturnType()))return List.of();
        return RETURNS_DEFAULTS.answer(call);
    });
    final AuditService audit=mock(AuditService.class);
    final DataExportService service=new DataExportService(accounts,tenants,jdbc,repository,audit);
    final String email="export-domains@example.test";
    void actor(String role){
        var actor=new Account();actor.setId(UUID.randomUUID());actor.setEmail(email);actor.setRoles(Set.of(role));
        actor.setOrganizationId(company);actor.setPrimaryBranchId(site);
        when(accounts.findByEmailIgnoreCase(email)).thenReturn(Optional.of(actor));
        when(tenants.effectiveOrganizationId(actor,null)).thenReturn(company);
        when(jdbc.queryForObject(anyString(),eq(Integer.class),any(UUID.class))).thenReturn(1);
        when(jdbc.queryForObject(anyString(),eq(Integer.class),any(UUID.class),any(UUID.class))).thenReturn(1);
    }
    Object export(String domain,String scope,UUID org,UUID branch,int page,int size){
        return ReflectionTestUtils.invokeMethod(service,domain,email,scope,org,branch,page,size);
    }
    @Test void domainsSupportAuthorizedCorporateAliasesAndAssignedBranchManager(){
        for(String role:List.of("ADMIN_EMPRESA","ADMIN","GERENTE_GENERAL","GERENTE","GERENTE_SEDE")){
            actor(role);String scope=role.equals("GERENTE_SEDE")?"SEDE":"EMPRESA";
            for(String domain:List.of("staff","inventory","assets","kardex")){
                Object page=assertDoesNotThrow(()->export(domain,scope,company,scope.equals("SEDE")?site:null,0,100));
                assertEquals(scope,new ObjectMapper().valueToTree(page).get("scope").asText());
            }
        }
    }
    @Test void noDomainCanBroadenTheManagersScopeOrGiveExcludedRolesAnExport(){
        for(String domain:List.of("staff","inventory","assets","kardex")){
            actor("GERENTE_SEDE");
            assertThrows(AccessDeniedException.class,()->export(domain,"SEDE",company,UUID.randomUUID(),0,100));
            assertThrows(AccessDeniedException.class,()->export(domain,"EMPRESA",company,null,0,100));
            assertThrows(AccessDeniedException.class,()->export(domain,"SEDE",UUID.randomUUID(),site,0,100));
            for(String role:List.of("RECEPCION","CLIENTE","AUDITOR","INVENTARIO","RECURSOS_HUMANOS","SOPORTE_PLATAFORMA")){
                actor(role);assertThrows(AccessDeniedException.class,()->export(domain,"SEDE",company,site,0,100));
            }
        }
        verifyNoInteractions(repository,audit);
    }
    @Test void domainsCapNavigationAndAuditEveryReturnedPage(){
        actor("ADMIN_EMPRESA");
        for(String domain:List.of("staff","inventory","assets","kardex")){
            Object result=assertDoesNotThrow(()->export(domain,"EMPRESA",company,null,49,200));
            var page=new ObjectMapper().valueToTree(result);
            assertEquals(50,page.get("totalPages").asInt());assertTrue(page.get("capped").asBoolean());
            assertFalse(page.get("hasNext").asBoolean());
            assertThrows(IllegalArgumentException.class,()->export(domain,"EMPRESA",company,null,50,200));
        }
        verify(audit).recordEvent(eq(email),eq("EXPORT_STAFF_PAGE"),eq("DataExport"),isNull(),anyString());
        verify(audit).recordEvent(eq(email),eq("EXPORT_KARDEX_PAGE"),eq("DataExport"),isNull(),anyString());
        verify(audit).recordEvent(eq(email),eq("EXPORT_ASSETS_PAGE"),eq("DataExport"),isNull(),anyString());
        verify(audit).recordEvent(eq(email),eq("EXPORT_INVENTORY_PAGE"),eq("DataExport"),isNull(),anyString());
        assertTrue(mockingDetails(repository).getInvocations().stream().filter(i->Set.of("staff","inventory","assets","kardex").contains(i.getMethod().getName()))
                .allMatch(i->i.getArgument(0).equals(new DataImportPolicy.Scope(false,true,company,null))&&i.getArgument(1).equals(200)&&i.getArgument(2).equals(9800)));
    }
    @Test void unavailableAuditPreventsDeliveringAnyDataset(){
        actor("ADMIN_EMPRESA");doThrow(new IllegalStateException("Audit unavailable")).when(audit).recordEvent(anyString(),anyString(),anyString(),isNull(),anyString());
        for(String domain:List.of("staff","inventory","assets","kardex"))assertThrows(IllegalStateException.class,()->export(domain,"EMPRESA",company,null,0,100));
        verify(audit).recordEvent(eq(email),eq("EXPORT_STAFF_PAGE"),eq("DataExport"),isNull(),anyString());
        verify(audit).recordEvent(eq(email),eq("EXPORT_KARDEX_PAGE"),eq("DataExport"),isNull(),anyString());
        verify(audit).recordEvent(eq(email),eq("EXPORT_ASSETS_PAGE"),eq("DataExport"),isNull(),anyString());
        verify(audit).recordEvent(eq(email),eq("EXPORT_INVENTORY_PAGE"),eq("DataExport"),isNull(),anyString());
    }
    @Test void mixedCorporateAndBranchManagerRoleCannotBroadenStaffBeyondItsPrimaryBranch(){
        for(String corporate:List.of("ADMIN_EMPRESA","ADMIN","GERENTE_GENERAL","GERENTE")){
            actor(corporate);
            accounts.findByEmailIgnoreCase(email).orElseThrow().setRoles(Set.of(corporate,"GERENTE_SEDE"));
            assertThrows(AccessDeniedException.class,()->service.staff(email,"EMPRESA",company,null,0,100));
            assertThrows(AccessDeniedException.class,()->service.staff(email,"SEDE",company,UUID.randomUUID(),0,100));
            assertDoesNotThrow(()->service.staff(email,"SEDE",company,null,0,100));
            assertDoesNotThrow(()->service.inventory(email,"EMPRESA",company,null,0,100));
        }
        verify(repository,times(4)).staff(new DataImportPolicy.Scope(false,false,company,site),100,0);
        verify(repository,times(4)).inventory(new DataImportPolicy.Scope(false,true,company,null),100,0);
    }
}
