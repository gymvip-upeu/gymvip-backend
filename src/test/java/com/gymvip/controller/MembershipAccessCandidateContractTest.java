package com.gymvip.controller;

import com.gymvip.entity.Account;
import com.gymvip.repository.MembershipAccessRepository;
import com.gymvip.security.TenantScopeResolver;
import com.gymvip.service.AuditService;
import com.gymvip.service.MembershipAccessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real controller/service serialization; persistence and scope resolution use fixtures, not a database. */
class MembershipAccessCandidateContractTest {
    private static final UUID ORGANIZATION = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID BRANCH = UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final UUID HOLDER = UUID.fromString("30000000-0000-4000-8000-000000000001");
    private static final UUID FIRST = UUID.fromString("40000000-0000-4000-8000-000000000001");
    private static final UUID SECOND = UUID.fromString("40000000-0000-4000-8000-000000000002");
    private final MembershipAccessRepository records = mock(MembershipAccessRepository.class);
    private final TenantScopeResolver scopes = mock(TenantScopeResolver.class);
    private final AuditService audit = mock(AuditService.class);
    private final MembershipAccessService service = new MembershipAccessService(records, scopes, audit, Clock.systemUTC());
    private final UsernamePasswordAuthenticationToken auth =
            new UsernamePasswordAuthenticationToken("candidate-contract@example.test", "unused", List.of());
    private MockMvc mvc;

    @BeforeEach
    void fixture() {
        var actor = new Account(UUID.randomUUID(), auth.getName(), "unused", Set.of("ADMIN_EMPRESA"), "ACTIVO", false);
        when(scopes.resolveActor(auth)).thenReturn(actor);
        when(scopes.operationalScope(auth, ORGANIZATION, BRANCH))
                .thenReturn(new TenantScopeResolver.OperationalScope(ORGANIZATION, BRANCH));
        when(records.client(HOLDER)).thenReturn(holderIn(BRANCH));
        mvc = MockMvcBuilders.standaloneSetup(new MembershipAccessController(service)).build();
    }

    @Test
    void candidatesKeepExactJsonFieldsNullCodeOrderAndScopedSearch() throws Exception {
        when(records.familyCandidates(HOLDER, BRANCH, "Socio"))
                .thenReturn(List.of(new MembershipAccessRepository.Candidate(FIRST, "Socio sintético A", "SOC-001"),
                        new MembershipAccessRepository.Candidate(SECOND, "Socio sintético B", null)));

        mvc.perform(get("/api/v1/memberships/clients/" + HOLDER + "/access/family-candidates")
                        .principal(auth).param("organizationId", ORGANIZATION.toString())
                        .param("branchId", BRANCH.toString()).param("query", "  Socio  ").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        [{"id":"40000000-0000-4000-8000-000000000001","name":"Socio sintético A","code":"SOC-001"},
                         {"id":"40000000-0000-4000-8000-000000000002","name":"Socio sintético B","code":null}]
                        """, JsonCompareMode.STRICT));

        verify(records).familyCandidates(HOLDER, BRANCH, "Socio");
        verify(scopes).operationalScope(auth, ORGANIZATION, BRANCH);
        verifyNoInteractions(audit);
    }

    @Test
    void holderFromAnotherBranchIsRejectedBeforeCandidateSearch() {
        when(records.client(HOLDER)).thenReturn(holderIn(UUID.randomUUID()));

        assertThrows(AccessDeniedException.class,
                () -> service.candidates(auth, ORGANIZATION, BRANCH, HOLDER, "Socio"));

        verify(records, never()).familyCandidates(any(), any(), anyString());
        verifyNoInteractions(audit);
    }

    @Test
    void companyWideSearchRevalidatesTheHoldersActualBranch() {
        when(scopes.operationalScope(auth, ORGANIZATION, null))
                .thenReturn(new TenantScopeResolver.OperationalScope(ORGANIZATION, null));
        when(scopes.operationalScope(auth, ORGANIZATION, BRANCH)).thenThrow(new AccessDeniedException("Sede inactiva"));

        assertThrows(AccessDeniedException.class,
                () -> service.candidates(auth, ORGANIZATION, null, HOLDER, "Socio"));

        verify(records, never()).familyCandidates(any(), any(), anyString());
        verifyNoInteractions(audit);
    }

    private MembershipAccessRepository.Client holderIn(UUID branch) {
        return new MembershipAccessRepository.Client(HOLDER, ORGANIZATION, branch, "Titular sintético", "SOC-000", "ACTIVO");
    }
}
