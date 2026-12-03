package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.integration.ApiPeruDevRucClient;
import com.gymvip.security.TenantScopeResolver;
import com.gymvip.exception.ConflictException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class CompanyFiscalVerificationServiceTest {
    static final Instant NOW=Instant.parse("2026-12-02T12:00:00Z");
    final UUID id=UUID.randomUUID(),actorId=UUID.randomUUID();
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final TenantScopeResolver scope=mock(TenantScopeResolver.class);
    final CompanyRucLookupService provider=mock(CompanyRucLookupService.class);
    final AuditService audit=mock(AuditService.class);
    final CompanyFiscalVerificationService service=new CompanyFiscalVerificationService(jdbc,scope,provider,audit,Clock.fixed(NOW,ZoneOffset.UTC),new Transactions());
    CompanyFiscalVerificationServiceTest(){
        Account actor=new Account(actorId,"root@example.test","unused",Set.of("SUPER_ADMIN"),"ACTIVO",false);
        when(scope.resolveActorByEmail("root@example.test")).thenReturn(actor);when(scope.isGlobalPlatformRole(actor)).thenReturn(true);
        when(jdbc.queryForList(contains("FROM organization_requests"),eq(id))).thenAnswer(call->List.of(request()));
        when(jdbc.queryForMap(anyString(),eq(id))).thenReturn(Map.of("status","RECIBIDA"));
        when(jdbc.update(anyString(),any(Object[].class))).thenReturn(1);
    }
    Map<String,Object> request(){
        var row=new HashMap<String,Object>();row.put("id",id);row.put("ruc","20131312955");row.put("status","RECIBIDA");
        row.put("business_name","Empresa de prueba");row.put("updated_at_utc",Timestamp.from(NOW.minusSeconds(300)));return row;
    }
    ApiPeruDevRucClient.Lookup found(Instant at){return new ApiPeruDevRucClient.Lookup(true,"FOUND",false,"ok","20131312955","Empresa de prueba","ACTIVO","HABIDO","Lima",at);}
    CompanyFiscalVerificationService.Review review(String source,Instant at,String ref){
        return new CompanyFiscalVerificationService.Review("ACTIVO","HABIDO","Empresa de prueba","Representación revisada QA",false,source,at,ref);
    }
    @SuppressWarnings("unchecked")
    @Test void cachePreservesOriginalTimeReportsAgeAndRevalidatesRequestWithoutProvider(){
        when(jdbc.query(contains("FROM company_fiscal_checks"),any(RowMapper.class),any(Object[].class))).thenReturn(List.of(found(NOW.minusSeconds(120))));
        var result=service.verify("root@example.test",id);assertTrue(result.cached());assertEquals(120,result.cacheAgeSeconds());
        assertEquals(NOW.minusSeconds(120),result.checkedAt());verifyNoInteractions(provider);
        verify(jdbc).queryForList(contains("FOR UPDATE"),eq(id));
    }
    @SuppressWarnings("unchecked")
    @Test void cachedResultCannotEscapeAfterConcurrentRequestStatusOrRucChange(){
        when(jdbc.query(contains("FROM company_fiscal_checks"),any(RowMapper.class),any(Object[].class))).thenReturn(List.of(found(NOW.minusSeconds(120))));
        var changed=request();changed.put("status","RECHAZADA");
        when(jdbc.queryForList(contains("FOR UPDATE"),eq(id))).thenReturn(List.of(changed));
        assertThrows(ConflictException.class,()->service.verify("root@example.test",id));verifyNoInteractions(provider);
    }
    @Test void providerCallSuspendsCallerTransactionAndConcurrentMutationDiscardsItsResult(){
        when(provider.lookup("20131312955")).thenAnswer(call->{
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            var changed=request();changed.put("updated_at_utc",Timestamp.from(NOW));
            when(jdbc.queryForList(contains("FOR UPDATE"),eq(id))).thenReturn(List.of(changed));return found(NOW);
        });
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try{assertThrows(ConflictException.class,()->service.verify("root@example.test",id));}
        finally{TransactionSynchronizationManager.clear();}
        verify(jdbc,never()).update(contains("INSERT INTO company_fiscal_checks"),any(Object[].class));
    }
    @SuppressWarnings("unchecked")
    @Test void simultaneousSameRequestUsesOneProviderCall() throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        var saved=new java.util.concurrent.atomic.AtomicReference<ApiPeruDevRucClient.Lookup>();
        when(jdbc.query(contains("FROM company_fiscal_checks"),any(RowMapper.class),any(Object[].class)))
                .thenAnswer(call->saved.get()==null?List.of():List.of(saved.get()));
        when(jdbc.update(contains("INSERT INTO company_fiscal_checks"),any(Object[].class)))
                .thenAnswer(call->{saved.set(found(NOW));return 1;});
        when(provider.lookup("20131312955")).thenAnswer(call->{entered.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));return found(NOW);});
        try(var pool=Executors.newFixedThreadPool(2)){
            Future<ApiPeruDevRucClient.Lookup> first=pool.submit(()->service.verify("root@example.test",id));assertTrue(entered.await(5,TimeUnit.SECONDS));
            Future<ApiPeruDevRucClient.Lookup> second=pool.submit(()->service.verify("root@example.test",id));
            release.countDown();assertTrue(first.get(5,TimeUnit.SECONDS).success());assertTrue(second.get(5,TimeUnit.SECONDS).success());
        }
        verify(provider,times(1)).lookup("20131312955");
    }
    @Test void manualReviewWithoutMatchingProviderNeedsExplicitOfficialEvidence(){
        assertThrows(ConflictException.class,()->service.recordReview("root@example.test",id,review(null,null,null)));
        assertThrows(IllegalArgumentException.class,()->service.recordReview("root@example.test",id,review("SUNAT_MANUAL",NOW.plusSeconds(1),"SUNAT-QA-0001")));
        assertThrows(IllegalArgumentException.class,()->service.recordReview("root@example.test",id,review("SUNAT_MANUAL",NOW.minus(Duration.ofHours(25)),"SUNAT-QA-0001")));
        verify(jdbc,never()).update(contains("UPDATE organization_requests"),any(Object[].class));
    }
    @Test void completeManualEvidenceIsPersistedWithActorAndDoesNotConfirmContactOrApprove(){
        service.recordReview("root@example.test",id,review("SUNAT_MANUAL",NOW.minusSeconds(60),"SUNAT-QA-0001"));
        verify(jdbc).update(contains("INSERT INTO company_fiscal_checks"),any(UUID.class),eq(id),eq("20131312955"),eq("FOUND"),eq("SUNAT_MANUAL"),eq("Empresa de prueba"),eq("ACTIVO"),eq("HABIDO"),isNull(),eq(Timestamp.from(NOW.minusSeconds(60))),eq(actorId));
        verify(audit).recordEvent(eq("root@example.test"),eq("RECORD_MANUAL_COMPANY_RUC"),eq("CompanyFiscalCheck"),anyString(),argThat(details->details.contains("SUNAT-QA-0001")&&details.contains("2026-12-02T11:59:00Z")));
        verify(jdbc,never()).update(contains("approved_organization_id="),any(Object[].class));
        verify(jdbc).update(contains("verified_contact_at=CASE WHEN"),eq("ACTIVO"),eq("HABIDO"),eq("Empresa de prueba"),eq("Representación revisada QA"),eq(false),eq(Timestamp.from(NOW.minusSeconds(60))),eq("root@example.test"),eq(id));
    }
    @SuppressWarnings("unchecked")
    @Test void matchingFreshProviderProofAllowsReviewButModifiedFiscalFieldsCannotReuseIt(){
        when(jdbc.query(contains("FROM company_fiscal_checks"),any(RowMapper.class),any(Object[].class))).thenReturn(List.of(found(NOW.minusSeconds(120))));
        assertDoesNotThrow(()->service.recordReview("root@example.test",id,review(null,null,null)));
        var modified=new CompanyFiscalVerificationService.Review("ACTIVO","HABIDO","Otra empresa","Representación QA",true,null,null,null);
        assertThrows(ConflictException.class,()->service.recordReview("root@example.test",id,modified));
        verify(jdbc,never()).update(contains("INSERT INTO company_fiscal_checks"),any(Object[].class));
    }
    static class Transactions extends org.springframework.transaction.support.AbstractPlatformTransactionManager {
        protected Object doGetTransaction(){return new Object();}
        protected boolean isExistingTransaction(Object value){return TransactionSynchronizationManager.isActualTransactionActive();}
        protected void doBegin(Object tx,org.springframework.transaction.TransactionDefinition d){}
        protected Object doSuspend(Object tx){return new Object();}
        protected void doResume(Object tx,Object suspended){}
        protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus s){}
        protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus s){}
    }
}
