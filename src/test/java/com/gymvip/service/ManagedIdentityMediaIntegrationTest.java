package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.service.OwnEmailChangeService;
import com.gymvip.integration.CommsServiceClient;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real PostgreSQL/Flyway in CI only. No external delivery calls. */
@SpringBootTest @AutoConfigureMockMvc @Transactional
class ManagedIdentityMediaIntegrationTest {
 @Autowired MockMvc mvc; @Autowired JdbcTemplate jdbc; @Autowired ObjectMapper json;
 @Autowired PasswordEncoder passwords; @Autowired OwnEmailChangeService emails;
 @Autowired jakarta.persistence.EntityManager entities;
 @MockitoBean CommsServiceClient comms;
 UUID org,other,branch; String admin,foreign,collaborator;
 @BeforeEach void fixtures(){org=company();other=company();branch=branch(org);admin=account(org,branch,"ADMIN_EMPRESA");foreign=account(other,branch(other),"ADMIN_EMPRESA");collaborator=account(org,branch,"RECEPCION");}
 @Test void avatarIsOwnAuthenticatedRasterOnly() throws Exception {
  mvc.perform(multipart("/api/v1/auth/me/avatar").file(image()).with(user(admin).roles("ADMIN_EMPRESA")))
    .andExpect(status().isOk()).andExpect(jsonPath("$.avatarUrl").value("/api/v1/auth/me/avatar"));
  mvc.perform(get("/api/v1/auth/me/avatar").with(user(admin).roles("ADMIN_EMPRESA"))).andExpect(status().isOk()).andExpect(content().contentType("image/png"));
  mvc.perform(get("/api/v1/auth/me/avatar").with(user(foreign).roles("ADMIN_EMPRESA"))).andExpect(status().isNotFound());
  mvc.perform(multipart("/api/v1/auth/me/avatar").file(new MockMultipartFile("file","fake.png","image/png","<svg/>".getBytes())).with(user(admin).roles("ADMIN_EMPRESA"))).andExpect(status().isBadRequest());
 }
 @Test void commercialImagesRemainPrivateUntilLinkedAndPublished() throws Exception {
  String response=mvc.perform(multipart("/api/v1/organization/commercial-profile/media").file(image()).param("organizationId",org.toString()).with(user(admin).roles("ADMIN_EMPRESA")))
    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
  String id=json.readTree(response).get("id").asText(),url=json.readTree(response).get("url").asText();
  mvc.perform(get(url)).andExpect(status().isNotFound());
  mvc.perform(get("/api/v1/organization/commercial-profile/media/"+id).param("organizationId",org.toString()).with(user(foreign).roles("ADMIN_EMPRESA"))).andExpect(status().isForbidden());
  jdbc.update("INSERT INTO organization_commercial_profiles(organization_id,slug,headline,publish_status,gallery_urls_json) VALUES (?,?,?,'PUBLICADO',?)",org,"test-"+org,"Ficha de prueba",json.writeValueAsString(List.of(url)));
  jdbc.update("UPDATE organizations SET is_published=true WHERE id=?",org);
  mvc.perform(get(url)).andExpect(status().isOk());
  jdbc.update("UPDATE organization_commercial_profiles SET publish_status='OCULTO' WHERE organization_id=?",org);
  mvc.perform(get(url)).andExpect(status().isNotFound());
 }
 @Test void supportAttachmentsAreIdempotentAndRespectTicketCompany() throws Exception {
  var body=Map.of("requestId",UUID.randomUUID(),"subject","Problema de prueba","description","Detalle suficiente para soporte de pruebas");
  String result=mvc.perform(post("/api/v1/support/tickets").with(user(collaborator).roles("RECEPCION")).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
  String ticket=json.readTree(result).get("id").asText(),request=UUID.randomUUID().toString();
  String path="/api/v1/support/tickets/"+ticket+"/attachments";
  String attached=mvc.perform(multipart(path).file(image()).param("requestId",request).with(user(collaborator).roles("RECEPCION"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
  String id=json.readTree(attached).get("id").asText();
  mvc.perform(multipart(path).file(image()).param("requestId",request).with(user(collaborator).roles("RECEPCION"))).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
  mvc.perform(get(path+"/"+id).with(user(collaborator).roles("RECEPCION"))).andExpect(status().isOk());
  mvc.perform(get(path+"/"+id).with(user(foreign).roles("ADMIN_EMPRESA"))).andExpect(status().isForbidden());
 }
 @SuppressWarnings({"unchecked","rawtypes"})
 @Test void emailChangesOnlyAfterCodeVerificationAndRevokesAccess() {
  when(comms.sendAccountSecurityEmail(anyString(),anyString(),anyString(),anyMap())).thenReturn(new CommsServiceClient.CommsDispatchResult(true,"provider-fixture","ACEPTADO_PROVEEDOR",null));
  String destination=UUID.randomUUID()+"@example.test";
  var challenge=emails.start(admin,destination,"FixturePassword123!");
  assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM accounts WHERE email=?",Integer.class,admin));
  var variables=ArgumentCaptor.forClass(Map.class);
  verify(comms).sendAccountSecurityEmail(eq(destination),anyString(),eq("account_email_change"),variables.capture());
  String code=(String)variables.getValue().get("code");
  assertNotEquals(code,jdbc.queryForObject("SELECT code_hash FROM account_email_changes WHERE id=?",String.class,challenge.challengeId()));
  UUID owner=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,admin);
  jdbc.update("INSERT INTO sessions(token,account_id,expires_at,created_at) VALUES(?,?,NOW()+INTERVAL '1 hour',NOW())",UUID.randomUUID().toString(),owner);
  emails.confirm(admin,challenge.challengeId(),code);
  assertEquals(destination,jdbc.queryForObject("SELECT email FROM accounts WHERE id=?",String.class,owner));
  assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM sessions WHERE account_id=?",Integer.class,owner));
  assertNull(jdbc.queryForObject("SELECT code_hash FROM account_email_changes WHERE id=?",String.class,challenge.challengeId()));
  entities.clear();
  assertEquals(OwnEmailChangeService.Problem.INVALID_CODE,
      assertThrows(OwnEmailChangeService.Failure.class,()->emails.confirm(destination,challenge.challengeId(),code)).problem());
 }
 @Test void rejectsNormalizedSameAndUnavailableAddressesWithoutSending() throws Exception {
  String path="/api/v1/auth/me/email-change";
  mvc.perform(post(path).with(user(admin).roles("ADMIN_EMPRESA")).contentType(MediaType.APPLICATION_JSON)
        .content(json.writeValueAsString(Map.of("newEmail"," "+admin.toUpperCase(Locale.ROOT)+" ","password","FixturePassword123!"))))
    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("EMAIL_CHANGE_SAME_ADDRESS"));
  mvc.perform(post(path).with(user(admin).roles("ADMIN_EMPRESA")).contentType(MediaType.APPLICATION_JSON)
        .content(json.writeValueAsString(Map.of("newEmail",foreign,"password","FixturePassword123!"))))
    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_CHANGE_DESTINATION_UNAVAILABLE"));
  assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM account_email_changes WHERE new_email=?",Integer.class,foreign));
  verifyNoInteractions(comms);
 }
 @Test void expiredChallengeDoesNotChangeAccountOrRevokeSession() {
  when(comms.sendAccountSecurityEmail(anyString(),anyString(),anyString(),anyMap()))
    .thenReturn(new CommsServiceClient.CommsDispatchResult(true,"provider-fixture","ACEPTADO_PROVEEDOR",null));
  String destination=UUID.randomUUID()+"@example.test";
  var challenge=emails.start(admin,destination,"FixturePassword123!");
  UUID owner=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,admin);
  jdbc.update("INSERT INTO sessions(token,account_id,expires_at,created_at) VALUES(?,?,NOW()+INTERVAL '1 hour',NOW())",UUID.randomUUID().toString(),owner);
  jdbc.update("UPDATE account_email_changes SET expires_at=NOW()-INTERVAL '1 second',code_hash=? WHERE id=?",
      passwords.encode("012345"),challenge.challengeId());
  assertEquals(OwnEmailChangeService.Problem.INVALID_CODE,
      assertThrows(OwnEmailChangeService.Failure.class,()->emails.confirm(admin,challenge.challengeId(),"012345")).problem());
  assertEquals(admin,jdbc.queryForObject("SELECT email FROM accounts WHERE id=?",String.class,owner));
  assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM sessions WHERE account_id=?",Integer.class,owner));
 }
 @SuppressWarnings({"unchecked","rawtypes"})
 @Test void delayedCodeCanBeUsedAfterAnUnconfirmedDispatch() throws Exception {
  when(comms.sendAccountSecurityEmail(anyString(),anyString(),anyString(),anyMap()))
    .thenReturn(new CommsServiceClient.CommsDispatchResult(false,null,"DESCONOCIDO","test fixture"));
  String destination=UUID.randomUUID()+"@example.test";
  String path="/api/v1/auth/me/email-change";
  String request=json.writeValueAsString(Map.of("newEmail",destination,"password","FixturePassword123!"));
  var result=mvc.perform(post(path).with(user(admin).roles("ADMIN_EMPRESA")).contentType(MediaType.APPLICATION_JSON)
        .content(request)).andExpect(status().isConflict())
    .andExpect(jsonPath("$.code").value("EMAIL_CHANGE_DELIVERY_UNKNOWN"))
    .andExpect(jsonPath("$.expiresInMinutes").isNumber())
    .andReturn().getResponse().getContentAsString();
  UUID challenge=UUID.fromString(json.readTree(result).get("challengeId").asText());
  mvc.perform(post(path).with(user(admin).roles("ADMIN_EMPRESA")).contentType(MediaType.APPLICATION_JSON).content(request))
    .andExpect(status().isConflict()).andExpect(jsonPath("$.challengeId").value(challenge.toString()));
  var variables=ArgumentCaptor.forClass(Map.class);
  verify(comms).sendAccountSecurityEmail(eq(destination),anyString(),eq("account_email_change"),variables.capture());
  String code=(String)variables.getValue().get("code");
  String differentCode="000000".equals(code)?"000001":"000000";
  assertEquals(OwnEmailChangeService.Problem.INVALID_CODE,
      assertThrows(OwnEmailChangeService.Failure.class,()->emails.confirm(admin,challenge,differentCode)).problem());
  assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM accounts WHERE email=?",Integer.class,admin));
  emails.confirm(admin,challenge,code);
  assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM accounts WHERE email=?",Integer.class,destination));
  assertNull(jdbc.queryForObject("SELECT code_hash FROM account_email_changes WHERE id=?",String.class,challenge));
 }
 private MockMultipartFile image() throws Exception {var out=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(8,8,BufferedImage.TYPE_INT_RGB),"png",out);return new MockMultipartFile("file","foto.png","image/png",out.toByteArray());}
 private UUID company(){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,?)",id,id.toString(),"Empresa media QA");return id;}
 private UUID branch(UUID org){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,?)",id,org,id.toString(),"Sede QA");return id;}
 private String account(UUID org,UUID branch,String role){UUID id=UUID.randomUUID();String email=id+"@example.test";jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id) VALUES(?,?,?,?,?)",id,email,passwords.encode("FixturePassword123!"),org,branch);jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,role);return email;}
}
