package com.gymvip.security;
import com.gymvip.features.auth.application.DelegatedRecoveryService;
import com.gymvip.features.auth.dto.PasswordResetResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.UUID;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
@SpringBootTest @AutoConfigureMockMvc
class DelegatedRecoveryRouteIntegrationTest {
 @Autowired MockMvc mvc;
 @MockitoBean DelegatedRecoveryService recovery;
 @Test void hrRouteReachesTheSameDelegationPolicyAsOtherStaff() throws Exception {
  UUID target=UUID.randomUUID();
  when(recovery.request(eq("hr@example.test"),eq(target),isNull(),isNull(),eq("test-password"),eq("Solicitud del titular")))
    .thenReturn(new PasswordResetResponse("Solicitud registrada"));
  mvc.perform(post("/api/v1/security/accounts/"+target+"/recovery").with(user("hr@example.test").roles("RECURSOS_HUMANOS"))
   .contentType("application/json").content("{\"password\":\"test-password\",\"reason\":\"Solicitud del titular\"}"))
   .andExpect(status().isOk());
  verify(recovery).request(eq("hr@example.test"),eq(target),isNull(),isNull(),anyString(),anyString());
 }
 @Test void anonymousRecoveryIsRejectedBeforeTheService() throws Exception {
  mvc.perform(post("/api/v1/security/accounts/"+UUID.randomUUID()+"/recovery").contentType("application/json")
    .content("{\"password\":\"test-password\",\"reason\":\"Solicitud del titular\"}"))
    .andExpect(status().isUnauthorized());
  verifyNoInteractions(recovery);
 }
}
