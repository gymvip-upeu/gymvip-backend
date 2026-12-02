package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import com.gymvip.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class SaasFiscalApprovalEvidenceTest {
    @Test void completeLookingFieldsWithoutMatchingRecentFiscalHistoryCannotApprove(){
        var jdbc=mock(JdbcTemplate.class);var accounts=mock(AccountRepository.class);
        var repository=new SaasPlatformRepository(jdbc,accounts,mock(PasswordEncoder.class),mock(AuditService.class));
        UUID id=UUID.randomUUID();var request=new HashMap<String,Object>();
        request.put("id",id);request.put("status","RECIBIDA");request.put("ruc","20131312955");request.put("business_name","Empresa QA");request.put("verified_business_name","Empresa QA");
        request.put("fiscal_status","ACTIVO");request.put("fiscal_condition","HABIDO");request.put("verified_contact_at",Timestamp.from(Instant.now()));
        request.put("fiscal_reviewed_at",Timestamp.from(Instant.now()));request.put("fiscal_reviewed_by","root@example.test");request.put("representative_evidence","Representación QA");request.put("legal_accepted",true);
        when(jdbc.queryForList(contains("FROM organization_requests"),eq(id))).thenReturn(List.of(request));
        assertThrows(ConflictException.class,()->repository.approveAndProvisionCompanyRequest(id,"root@example.test",false));
        verifyNoInteractions(accounts);verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
    @Test void legacyRepositoryEntryPointCannotInventUnattributedFiscalVerification(){
        var jdbc=mock(JdbcTemplate.class);
        var repository=new SaasPlatformRepository(jdbc,mock(AccountRepository.class),mock(PasswordEncoder.class),mock(AuditService.class));
        assertThrows(ConflictException.class,()->repository.recordCompanyVerification(UUID.randomUUID(),"ACTIVO","HABIDO","Empresa QA","Representación QA",true,"root@example.test"));
        verifyNoInteractions(jdbc);
    }
}
