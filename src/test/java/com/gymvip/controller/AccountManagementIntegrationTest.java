package com.gymvip.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.CreateStaffAccountRequest;
import com.gymvip.dto.LoginRequest;
import com.gymvip.dto.UpdateStaffRoleRequest;
import com.gymvip.dto.UpdateStaffStatusRequest;
import com.gymvip.dto.AuthResponse;
import com.gymvip.service.AuthService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@org.springframework.context.annotation.Import(com.gymvip.support.IsolatedPostgresTestConfiguration.class)
@org.springframework.test.context.TestPropertySource(properties={"spring.config.import=","app.seed.dev-defaults-enabled=false"})
@SpringBootTest
@AutoConfigureMockMvc
public class AccountManagementIntegrationTest {
    @Autowired org.springframework.context.ApplicationContext staffFixtureContext;


    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AuthService authService;

    private String adminToken;
    private String recepcionToken;

    @BeforeEach
    void setUp() {
        com.gymvip.support.IsolatedStaffFixtures.ensure(staffFixtureContext);
        AuthResponse adminLogin = authService.login(new LoginRequest("admin@vipcenterfit.pe", "Admin123!"), "127.0.0.1", "test-agent");
        adminToken = adminLogin.token();

        AuthResponse recepcionLogin = authService.login(new LoginRequest("recepcion@vipcenterfit.pe", "Recepcion123!"), "127.0.0.1", "test-agent");
        recepcionToken = recepcionLogin.token();
    }

    @Test
    @DisplayName("Admin puede autenticarse y listar las cuentas de personal (HU-04 P0)")
    void adminCanAuthenticateAndListStaff() throws Exception {
        mockMvc.perform(get("/api/v1/accounts")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(greaterThanOrEqualTo(2))))
                .andExpect(jsonPath("$[0].email").isNotEmpty())
                .andExpect(jsonPath("$[0].passwordHash").doesNotExist()); // No expone contraseñas
    }

    @Test
    @DisplayName("RECEPCION NO tiene permiso para listar cuentas de personal (HTTP 403 - HU-04)")
    void recepcionForbiddenFromAccounts() throws Exception {
        mockMvc.perform(get("/api/v1/accounts")
                        .header("Authorization", "Bearer " + recepcionToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Petición sin autenticación es rechazada (HTTP 401)")
    void unauthenticatedForbidden() throws Exception {
        mockMvc.perform(get("/api/v1/accounts"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("ADMIN registra nueva cuenta de trabajador (RECEPCION) y valida duplicados")
    void adminCreatesWorkerAccount() throws Exception {
        String uniqueEmail = "cajero." + UUID.randomUUID().toString().substring(0, 6) + "@vipcenterfit.pe";
        CreateStaffAccountRequest request = new CreateStaffAccountRequest(
                uniqueEmail,
                "Temporal1234!",
                "RECEPCION"
        );

        // Crear cuenta exitosamente
        mockMvc.perform(post("/api/v1/accounts")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.email").value(uniqueEmail.toLowerCase()))
                .andExpect(jsonPath("$.status").value("ACTIVO"))
                .andExpect(jsonPath("$.roles", hasItem("RECEPCION")));

        // Intento duplicado con mismo correo devuelve 409 Conflict
        mockMvc.perform(post("/api/v1/accounts")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RESOURCE_CONFLICT"));
    }

    @Test
    @DisplayName("Rechazo de creación con rol no staff o inexistente (CLIENTE / ROL_INEXISTENTE) con HTTP 400")
    void invalidStaffRoleRejected() throws Exception {
        for (String invalidRole : java.util.List.of("CLIENTE", "ROL_INEXISTENTE")) {
            CreateStaffAccountRequest request = new CreateStaffAccountRequest(
                    "usuario.invalido@vipcenterfit.pe",
                    "Password123!",
                    invalidRole
            );

            mockMvc.perform(post("/api/v1/accounts")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    @DisplayName("ADMIN autorizado puede crear colaborador con rol Enterprise ENTRENADOR")
    void validEnterpriseTrainerRoleAccepted() throws Exception {
        String email = "coach." + UUID.randomUUID().toString().substring(0, 6) + "@vipcenterfit.pe";
        CreateStaffAccountRequest request = new CreateStaffAccountRequest(
                email,
                "Password123!",
                "ENTRENADOR"
        );

        mockMvc.perform(post("/api/v1/accounts")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.roles", hasItem("ENTRENADOR")));
    }

    @Test
    @DisplayName("ADMIN puede cambiar el rol y el estado de un trabajador")
    void adminCanUpdateRoleAndStatus() throws Exception {
        String uniqueEmail = "staff." + UUID.randomUUID().toString().substring(0, 6) + "@vipcenterfit.pe";
        CreateStaffAccountRequest request = new CreateStaffAccountRequest(
                uniqueEmail,
                "Password123!",
                "RECEPCION"
        );

        String createResp = mockMvc.perform(post("/api/v1/accounts")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        String accountId = objectMapper.readTree(createResp).get("id").asText();

        // Asignar otro rol operativo
        mockMvc.perform(patch("/api/v1/accounts/" + accountId + "/role")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateStaffRoleRequest("ENTRENADOR"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles", hasItem("ENTRENADOR")));

        // Inactivar cuenta
        mockMvc.perform(patch("/api/v1/accounts/" + accountId + "/status")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateStaffStatusRequest("INACTIVO"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INACTIVO"));
    }

    @Test
    @DisplayName("Protección crítica: se impide inactivar al último administrador activo del sistema")
    void cannotInactivateLastAdmin() throws Exception {
        String listResp = mockMvc.perform(get("/api/v1/accounts")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        var nodes = objectMapper.readTree(listResp);
        String lastAdminId = null;
        int adminCount = 0;
        for (var node : nodes) {
            boolean isAdmin = false;
            for (var role : node.get("roles")) {
                if (role.asText().equals("ADMIN_EMPRESA")) {
                    isAdmin = true;
                    break;
                }
            }
            if (isAdmin && "ACTIVO".equalsIgnoreCase(node.get("status").asText())) {
                adminCount++;
                lastAdminId = node.get("id").asText();
            }
        }

        if (adminCount == 1 && lastAdminId != null) {
            mockMvc.perform(patch("/api/v1/accounts/" + lastAdminId + "/status")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new UpdateStaffStatusRequest("INACTIVO"))))
                    .andExpect(status().isConflict());
        }
    }
}
