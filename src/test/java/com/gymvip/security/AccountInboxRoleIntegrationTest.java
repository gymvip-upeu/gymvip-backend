package com.gymvip.security;

import com.gymvip.features.auth.application.AuthService;
import com.gymvip.features.auth.dto.LoginRequest;
import com.gymvip.exception.InvalidCredentialsException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AccountInboxRoleIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired AuthService auth;
    @Autowired PasswordEncoder passwords;

    @ParameterizedTest
    @ValueSource(strings={"SUPER_ADMIN","SOPORTE_PLATAFORMA","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","AUDITOR_EMPRESA","CONTADOR","RECURSOS_HUMANOS","RECEPCION","ENTRENADOR","CLIENTE"})
    void everyCanonicalRoleCanReadItsOwnSessionAndInbox(String role) throws Exception {
        String email=account(role,false,null);
        mvc.perform(get("/api/v1/member-app/session").with(user(email).roles(role))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/member-app/inbox").with(user(email).roles(role))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/preferences").with(user(email).roles(role))).andExpect(status().isOk());
        mvc.perform(put("/api/v1/preferences").with(user(email).roles(role)).contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"showGuides\":false}")).andExpect(status().isOk());
    }

    @Test void supportStillCannotReadMemberWorkspace() throws Exception {
        String email=account("SOPORTE_PLATAFORMA",false,null);
        mvc.perform(get("/api/v1/member-app/me").with(user(email).roles("SOPORTE_PLATAFORMA"))).andExpect(status().isForbidden());
    }

    @Test void anonymousUserCannotReadAccountInbox() throws Exception {
        mvc.perform(get("/api/v1/member-app/inbox")).andExpect(status().isUnauthorized());
    }

    @Test void directoryDniLoginRequiresOneVerifiedIdentityWithoutGuessingBetweenAccounts() throws Exception {
        String dni=String.format("%08d",Math.floorMod(UUID.randomUUID().hashCode(),100000000));
        String first=account("CLIENTE",true,dni);
        var session=auth.login(new LoginRequest(dni,"TestAccount123!"),"127.0.0.87","ci-inbox");
        assertEquals(first,session.email());
        mvc.perform(get("/api/v1/preferences").header("Authorization","Bearer "+session.token())).andExpect(status().isOk());
        mvc.perform(get("/api/v1/member-app/me").header("Authorization","Bearer "+session.token())).andExpect(status().isForbidden());
        account("CLIENTE",true,dni);
        assertThrows(InvalidCredentialsException.class,()->auth.login(new LoginRequest(dni,"TestAccount123!"),"127.0.0.87","ci-inbox"));
    }

    @Test void memberCannotReadOrAcknowledgeStaffOnlyAnnouncements() throws Exception {
        String email=account("CLIENTE",false,null);
        UUID account=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,email);
        jdbc.update("INSERT INTO clients(id,first_name,last_name,birth_date,email,account_id,branch_id) VALUES (?,'Socio','Prueba','1990-01-01',?,?,?)",UUID.randomUUID(),email,account,TenantScopeResolver.DEFAULT_BRANCH_ID);
        UUID staff=UUID.randomUUID(),everyone=UUID.randomUUID();
        jdbc.update("INSERT INTO gym_announcements(id,title,message,target_audience,created_by,organization_id) VALUES (?,'Operación reservada de personal','Privado','STAFF','ci',?)",staff,TenantScopeResolver.DEFAULT_ORG_ID);
        jdbc.update("INSERT INTO gym_announcements(id,title,message,target_audience,created_by,organization_id) VALUES (?,'Aviso público de prueba','Público','TODOS','ci',?)",everyone,TenantScopeResolver.DEFAULT_ORG_ID);
        String body=mvc.perform(get("/api/v1/member-app/inbox").with(user(email).roles("CLIENTE"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(body.contains(everyone.toString()));
        assertFalse(body.contains(staff.toString()));
        mvc.perform(post("/api/v1/member-app/inbox/"+staff+"/read").with(user(email).roles("CLIENTE"))).andExpect(status().isNotFound());
    }

    @Test void staffCanReadAndAcknowledgeStaffAudienceButDirectoryAccountCannot() throws Exception {
        UUID notice=UUID.randomUUID();
        jdbc.update("INSERT INTO gym_announcements(id,title,message,target_audience,created_by,organization_id) VALUES (?,'Personal de sede','Privado','STAFF','ci',?)",notice,TenantScopeResolver.DEFAULT_ORG_ID);
        String employee=account("RECEPCION",false,null),prospect=account("CLIENTE",true,null);
        String body=mvc.perform(get("/api/v1/member-app/inbox").with(user(employee).roles("RECEPCION"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(body.contains(notice.toString()));
        mvc.perform(post("/api/v1/member-app/inbox/"+notice+"/read").with(user(employee).roles("RECEPCION"))).andExpect(status().isOk());
        String other=mvc.perform(get("/api/v1/member-app/inbox").with(user(prospect).roles("CLIENTE"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(other.contains(notice.toString()));
        mvc.perform(post("/api/v1/member-app/inbox/"+notice+"/read").with(user(prospect).roles("CLIENTE"))).andExpect(status().isNotFound());
    }

    private String account(String role,boolean directory,String dni) {
        UUID id=UUID.randomUUID(); String email=id+"@example.test";
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,directory_only) VALUES (?,?,?,?,?,?)",id,email,passwords.encode("TestAccount123!"),TenantScopeResolver.DEFAULT_ORG_ID,TenantScopeResolver.DEFAULT_BRANCH_ID,directory);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,role);
        if (dni!=null) jdbc.update("INSERT INTO member_identities(account_id,declared_dni,birth_date,email_verified_at,whatsapp_verified_at,terms_version,consented_at) VALUES (?,?,'1990-01-01',NOW(),NOW(),'v2.1-2026-11-29',NOW())",id,dni);
        return email;
    }
}
