package com.gymvip.security;

import com.gymvip.entity.Account;
import com.gymvip.enterprise.BranchEntity;
import com.gymvip.enterprise.BranchRepository;
import com.gymvip.repository.AccountRepository;
import com.gymvip.features.organization.api.FacilityController;
import com.gymvip.features.communications.api.AnnouncementController;
import com.gymvip.features.reporting.api.ReportController;
import com.gymvip.features.reporting.application.ReportService;
import com.gymvip.features.reporting.application.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class LegacyOperationalContextTest {
    final UUID own = UUID.randomUUID(), selected = UUID.randomUUID(), branchId = UUID.randomUUID();
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final AccountRepository accounts = mock(AccountRepository.class);
    final BranchRepository branches = mock(BranchRepository.class);
    final TenantScopeResolver scope = new TenantScopeResolver(accounts, branches);
    final UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken("platform@example.test", "unused");
    @BeforeEach void fixtures() {
        Account actor = new Account(UUID.randomUUID(),auth.getName(),"unused",Set.of("SUPER_ADMIN"),"ACTIVO",false);
        actor.setOrganizationId(own);
        when(accounts.findByEmailIgnoreCase(auth.getName())).thenReturn(Optional.of(actor));
        BranchEntity branch = new BranchEntity();branch.setId(branchId);branch.setOrganizationId(selected);
        when(branches.findById(branchId)).thenReturn(Optional.of(branch));
    }
    @Test void facilitiesReadUsesSelectedCompanyRatherThanPlatformAccountCompany() throws Exception {
        MockMvc mvc=MockMvcBuilders.standaloneSetup(new FacilityController(jdbc,scope)).build();
        mvc.perform(get("/api/v1/facilities").param("organizationId",selected.toString()).principal(auth));
        var call=mockingDetails(jdbc).getInvocations().stream().filter(i->i.getMethod().getName().equals("query")).findFirst().orElseThrow();
        assertTrue(Arrays.asList(call.getArguments()).contains(selected),"Facility query must use selected company");
        assertFalse(Arrays.asList(call.getArguments()).contains(own),"Platform account default company is not operational context");
    }
    @Test void announcementsReadUsesSelectedBranchAsWellAsCompany() throws Exception {
        MockMvc mvc=MockMvcBuilders.standaloneSetup(new AnnouncementController(jdbc,scope,mock(AuditService.class))).build();
        mvc.perform(get("/api/v1/announcements").param("organizationId",selected.toString()).param("branchId",branchId.toString()).principal(auth));
        var call=mockingDetails(jdbc).getInvocations().stream().filter(i->i.getMethod().getName().equals("query")).findFirst().orElseThrow();
        assertTrue(Arrays.asList(call.getArguments()).contains(selected));
        assertTrue(Arrays.asList(call.getArguments()).contains(branchId));
    }
    @Test void reportCompanyAndBranchMustAgreeEvenForPlatform() throws Exception {
        ReportService reports=mock(ReportService.class);
        MockMvc mvc=MockMvcBuilders.standaloneSetup(new ReportController(reports,scope)).build();
        assertThrows(jakarta.servlet.ServletException.class,()->mvc.perform(get("/api/v1/reports")
                .param("from","2026-11-01").param("to","2026-11-29")
                .param("organizationId",own.toString()).param("branchId",branchId.toString()).principal(auth)));
        verifyNoInteractions(reports);
    }
}
