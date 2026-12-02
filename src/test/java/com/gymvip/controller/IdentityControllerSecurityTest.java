package com.gymvip.controller;

import com.gymvip.controller.IdentityController;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.DniLookupRequest;
import com.gymvip.dto.IdentityLookupResponse;
import com.gymvip.enums.IdentityLookupStatus;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.SessionRepository;
import com.gymvip.security.JwtService;
import com.gymvip.security.SecurityConfig;
import com.gymvip.security.TokenAuthenticationFilter;
import com.gymvip.service.IdentityLookupService;
import com.gymvip.service.AuditService;
import com.gymvip.security.TenantScopeResolver;
import com.gymvip.entity.Account;
import org.junit.jupiter.api.BeforeEach;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(IdentityController.class)
@Import({SecurityConfig.class, TokenAuthenticationFilter.class})
class IdentityControllerSecurityTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private IdentityLookupService identityLookupService;

    @MockitoBean
    private SessionRepository sessions;

    @MockitoBean
    private AccountRepository accounts;

    @MockitoBean
    private JwtService jwt;
    @MockitoBean private TenantScopeResolver scopes;
    @MockitoBean private AuditService audit;
    private final UUID company=UUID.randomUUID(),branch=UUID.randomUUID();
    @BeforeEach void scope(){
        when(scopes.resolveActor(any())).thenReturn(new Account());
        when(scopes.operationalScopeForActor(any(),nullable(UUID.class),nullable(UUID.class)))
                .thenReturn(new TenantScopeResolver.OperationalScope(company,branch));
    }

    @Test @WithMockUser(username="root@gymvip.pe",roles="SUPER_ADMIN")
    void superAdminCanLookupOnlyWithExplicitContextAndAuditContainsNoDni() throws Exception {
        when(identityLookupService.lookupDni("72819201")).thenReturn(IdentityLookupResponse.noEncontrado("72819201","Sin resultado"));
        mvc.perform(post("/api/v1/identity/dni/lookup").param("organizationId",company.toString()).param("branchId",branch.toString())
                .contentType(MediaType.APPLICATION_JSON).content("{\"dni\":\"72819201\"}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        verify(scopes).operationalScopeForActor(any(),eq(company),eq(branch));
        verify(audit).recordEvent(eq("root@gymvip.pe"),eq("DNI_LOOKUP_REQUESTED"),eq("IdentityLookup"),eq(company.toString()),argThat(details->!details.contains("72819201")&&!details.contains("Sin resultado")));
    }

    @Test @WithMockUser(username="root@gymvip.pe",roles="SUPER_ADMIN")
    void superAdminWithoutCompanyCannotCallIdentityProvider() throws Exception {
        when(scopes.operationalScopeForActor(any(),isNull(),isNull())).thenThrow(new IllegalArgumentException("Selecciona una empresa."));
        mvc.perform(get("/api/v1/identity/dni/lookup").param("dni","72819201")).andExpect(status().isBadRequest());
        verifyNoInteractions(identityLookupService,audit);
    }

    @Test @WithMockUser(username="recepcion@gymvip.pe",roles="RECEPCION")
    void foreignCompanyIsDeniedBeforeProviderOrAudit() throws Exception {
        UUID foreign=UUID.randomUUID();
        when(scopes.operationalScopeForActor(any(),eq(foreign),isNull())).thenThrow(new org.springframework.security.access.AccessDeniedException("Ámbito ajeno."));
        mvc.perform(get("/api/v1/identity/dni/lookup").param("dni","72819201").param("organizationId",foreign.toString())).andExpect(status().isForbidden());
        verifyNoInteractions(identityLookupService,audit);
    }

    @Test
    @DisplayName("ADMIN puede consultar DNI y recibir 200 OK")
    @WithMockUser(username = "admin@gymvip.pe", roles = {"ADMIN"})
    void testAdminCanLookupDni() throws Exception {
        when(identityLookupService.lookupDni("72819201"))
                .thenReturn(IdentityLookupResponse.encontrado("72819201", "MARIANA", "TORRES", "RAMOS"));

        DniLookupRequest request = new DniLookupRequest("72819201");

        mvc.perform(post("/api/v1/identity/dni/lookup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ENCONTRADO"))
                .andExpect(jsonPath("$.dni").value("72819201"))
                .andExpect(jsonPath("$.nombres").value("MARIANA"))
                .andExpect(jsonPath("$.apellidos").value("TORRES RAMOS"));
    }

    @Test
    @DisplayName("RECEPCION puede consultar DNI y recibir 200 OK")
    @WithMockUser(username = "recepcion@gymvip.pe", roles = {"RECEPCION"})
    void testRecepcionCanLookupDni() throws Exception {
        when(identityLookupService.lookupDni("72819201"))
                .thenReturn(IdentityLookupResponse.encontrado("72819201", "MARIANA", "TORRES", "RAMOS"));

        DniLookupRequest request = new DniLookupRequest("72819201");

        mvc.perform(post("/api/v1/identity/dni/lookup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ENCONTRADO"));
    }

    @Test
    @DisplayName("CLIENTE no puede consultar DNI (403 Forbidden)")
    @WithMockUser(username = "cliente@gymvip.pe", roles = {"CLIENTE"})
    void testClienteForbidden() throws Exception {
        DniLookupRequest request = new DniLookupRequest("72819201");

        mvc.perform(post("/api/v1/identity/dni/lookup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Petición sin autenticación es rechazada (401 Unauthorized)")
    void testUnauthenticatedUnauthorized() throws Exception {
        DniLookupRequest request = new DniLookupRequest("72819201");

        mvc.perform(post("/api/v1/identity/dni/lookup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("DNI con menos de 8 dígitos es rechazado con 400 Bad Request")
    @WithMockUser(username = "admin@gymvip.pe", roles = {"ADMIN"})
    void testInvalidDniBadRequest() throws Exception {
        DniLookupRequest request = new DniLookupRequest("1234");

        mvc.perform(post("/api/v1/identity/dni/lookup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("GET /api/v1/identity/dni/lookup permite a ADMIN consultar DNI por query param (200 OK)")
    @WithMockUser(username = "admin@gymvip.pe", roles = {"ADMIN"})
    void testAdminCanLookupDniViaGet() throws Exception {
        when(identityLookupService.lookupDni("72819201"))
                .thenReturn(IdentityLookupResponse.encontrado("72819201", "MARIANA", "TORRES", "RAMOS"));

        mvc.perform(get("/api/v1/identity/dni/lookup")
                        .param("dni", "72819201"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ENCONTRADO"))
                .andExpect(jsonPath("$.dni").value("72819201"))
                .andExpect(jsonPath("$.nombres").value("MARIANA"))
                .andExpect(jsonPath("$.apellidos").value("TORRES RAMOS"));
    }

    @Test
    @DisplayName("GET /api/v1/identity/dni/lookup permite a RECEPCION consultar DNI (200 OK)")
    @WithMockUser(username = "recepcion@gymvip.pe", roles = {"RECEPCION"})
    void testRecepcionCanLookupDniViaGet() throws Exception {
        when(identityLookupService.lookupDni("72819201"))
                .thenReturn(IdentityLookupResponse.encontrado("72819201", "MARIANA", "TORRES", "RAMOS"));

        mvc.perform(get("/api/v1/identity/dni/lookup")
                        .param("dni", "72819201"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ENCONTRADO"));
    }

    @Test
    @DisplayName("GET /api/v1/identity/dni/lookup con DNI no numérico o corto es rechazado con 400 Bad Request")
    @WithMockUser(username = "admin@gymvip.pe", roles = {"ADMIN"})
    void testGetInvalidDniBadRequest() throws Exception {
        mvc.perform(get("/api/v1/identity/dni/lookup")
                        .param("dni", "123"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Método no soportado (DELETE) devuelve 405 Method Not Allowed en vez de 500")
    @WithMockUser(username = "admin@gymvip.pe", roles = {"ADMIN"})
    void testMethodNotAllowedReturns405() throws Exception {
        mvc.perform(delete("/api/v1/identity/dni/lookup"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
    }
}
