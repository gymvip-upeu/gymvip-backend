package com.gymvip.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class TechnicalDiagnosticsSecurityTest {
    @Autowired MockMvc mvc;

    @ParameterizedTest
    @ValueSource(strings={"ADMIN","ADMIN_EMPRESA","GERENTE","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","AUDITOR",
            "AUDITOR_EMPRESA","SOPORTE_PLATAFORMA","CONTADOR","RECURSOS_HUMANOS","ENTRENADOR","CLIENTE"})
    void otherRolesCannotCallTechnicalEndpointsEvenWithOldIntegrationAuthority(String role) throws Exception {
        for (String path:new String[]{"/api/v1/system/status","/system/status","/api/v1/channels/status","/api/v1/system/integrations"}) {
            mvc.perform(get(path).with(user("security@example.test").authorities(
                    new SimpleGrantedAuthority("ROLE_"+role),new SimpleGrantedAuthority("integrations.read"),
                    new SimpleGrantedAuthority("facilities.update_status")))).andExpect(status().isForbidden());
        }
    }

    @Test void superAdminReadsSystemStatusAndPublicLivenessRemainsAvailable() throws Exception {
        mvc.perform(get("/api/v1/system/status").with(user("platform@example.test").roles("SUPER_ADMIN"))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/system/integrations").with(user("platform@example.test").roles("SUPER_ADMIN"))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/health/liveness")).andExpect(status().isOk());
    }
}
