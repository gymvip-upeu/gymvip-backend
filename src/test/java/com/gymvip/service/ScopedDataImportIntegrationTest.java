package com.gymvip.service;

import com.gymvip.service.AuditService;
import com.gymvip.service.DashboardService;
import com.gymvip.service.DataImportFailureAudit;
import com.gymvip.model.DataImportPolicy;
import com.gymvip.validator.DataImportRowValidation;
import com.gymvip.service.DataImportService;
import com.gymvip.service.DataImportTemplateService;
import com.gymvip.service.IncidentService;
import com.gymvip.service.ReportService;
import com.gymvip.dto.UpdateStaffStatusRequest;
import org.apache.poi.ss.usermodel.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.web.servlet.MockMvc;
import java.io.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doThrow;

/** PostgreSQL only in CI; no provider sends. Exercises real import writes and tenant enforcement. */
@SpringBootTest(properties="app.member-access.email-enabled=false") @AutoConfigureMockMvc @Transactional
class ScopedDataImportIntegrationTest {
 @Autowired DataImportService imports; @Autowired DataImportTemplateService templates; @Autowired JdbcTemplate jdbc;
 @Autowired MockMvc mvc;
 @Autowired AccountService staffAccounts;
 @MockitoBean DataImportFailureAudit failureAudit;
 @MockitoSpyBean PlanService planService;
 @Test void importsACompanyWorkspaceWithoutInventingConsentOrPublication() throws Exception {
  UUID org=company(),other=company(),branch=branch(org);String code=org.toString(),branchCode=branch.toString();
  String actor=account(org,branch,"ADMIN_EMPRESA"),trainer=account(org,branch,"ENTRENADOR");
  byte[] empty=templates.generateWorkbook(DataImportTemplateService.TemplateVariant.EMPTY,new DataImportPolicy.Scope(false,true,org,null),List.of());
  byte[] bytes;
  String member=UUID.randomUUID()+"@example.test",staff=UUID.randomUUID()+"@example.test";
  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(empty));var out=new ByteArrayOutputStream()) {
   row(wb,"SEDES",code,"nueva","Sede importada","Lima","Centro","Dirección QA","","50");
   row(wb,"PERSONAL",code,branchCode,staff,"Ana","Prueba","RECEPCION","");
   row(wb,"MIEMBROS",code,branchCode,"Nombre","Apellido","PE","DNI","00000991","1990-01-01","",member);
   row(wb,"PLANES",code,"Plan QA "+org,"Plan de prueba","30","100.00","","Condiciones de prueba");
   row(wb,"CLASES",code,branchCode,"Clase QA","FUNCIONAL",trainer,LocalDate.now(ZoneId.of("America/Lima")).plusDays(10)+"T18:00","60","20");
   row(wb,"PERFIL_COMERCIAL",code,"gym-import-"+org,"Gym QA","Propuesta de prueba","Descripción de prueba","[]","{}","[]","Referencia de prueba","","","");
   wb.write(out);bytes=out.toByteArray();
  }
  var file=new MockMultipartFile("file","empresa.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",bytes);
  assertThrows(org.springframework.security.access.AccessDeniedException.class,()->imports.previewImport(file,actor,other,null,null));
  var preview=imports.previewImport(file,actor,org,null,null);
  assertTrue(preview.readyForImport(),()->preview.sampleRowsBySheet().toString()+preview.dependencyIssues());
  var result=imports.confirmImport(file,actor,org,null,"CREATE_ONLY",null,preview.previewHash(),true);
  assertEquals("SUCCESS",result.status());assertEquals(6,result.totalInserted());
  assertEquals("PENDIENTE_ACTIVACION",jdbc.queryForObject("SELECT status FROM accounts WHERE email=?",String.class,staff));
  assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM clients c JOIN branches b ON b.id=c.branch_id WHERE c.email=? AND b.organization_id=?",Integer.class,member,org));
  assertEquals("BORRADOR",jdbc.queryForObject("SELECT publish_status FROM organization_commercial_profiles WHERE organization_id=?",String.class,org));
  assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM gym_classes WHERE organization_id=?",Integer.class,org));
  assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM plans WHERE organization_id=?",Integer.class,other));
 }
 @Test void globalBatchContinuesAfterVerifiedApprovalAndStaffActivationWithoutRecreatingCompletedRows() throws Exception {
  UUID oldOrg=company(),oldBranch=branch(oldOrg);
  String actor=account(oldOrg,oldBranch,"SUPER_ADMIN"),employee=account(oldOrg,oldBranch,"ADMIN_EMPRESA");
  String companyCode="qa-pendiente-"+UUID.randomUUID(),siteCode="qa-site",taxId="99000000111";
  String trainer="trainer-"+UUID.randomUUID()+"@example.test";
  String scope="GLOBAL_MULTIEMPRESA";
  var permitted=imports.getImportScopes(actor);
  assertEquals(scope,permitted.defaultScope());
  assertEquals(List.of("EMPRESA","SEDE"),imports.getImportScopes(employee).scopes());
  mvc.perform(get("/api/v1/data-import/templates/empty").param("scope",scope).with(user(employee).roles("SUPER_ADMIN")))
     .andExpect(status().isForbidden());
  byte[] empty=templates.generateWorkbook(DataImportTemplateService.TemplateVariant.EMPTY,new DataImportPolicy.Scope(true,true,null,null),List.of());
  byte[] bytes;
  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(empty));var out=new ByteArrayOutputStream()){
   row(wb,"EMPRESAS",companyCode,"Empresa sintética QA",taxId,"contact@example.test");
   row(wb,"SEDES",companyCode,siteCode,"Sede sintética","Lima","Lima","Dirección sintética","","100");
   row(wb,"PERSONAL",companyCode,siteCode,trainer,"Ana","Sintética","ENTRENADOR","");
   row(wb,"CLASES",companyCode,siteCode,"Clase sintética","FUNCIONAL",trainer,LocalDate.now(ZoneId.of("America/Lima")).plusDays(30)+"T18:00","60","20");
   row(wb,"PLANES",oldOrg.toString(),"Plan autorizado QA","", "30","50.00","","");
   wb.write(out);bytes=out.toByteArray();
  }
  var file=new MockMultipartFile("file","global-qa.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",bytes);
  assertThrows(org.springframework.security.access.AccessDeniedException.class,()->imports.previewImport(file,employee,null,null,null,scope));
  var preview=imports.previewImport(file,actor,null,null,null,scope);
  assertTrue(preview.readyForImport());
  assertEquals(4,preview.stagedRecords());
  String exclusions="[{\"sheetName\":\"PLANES\",\"rowNumber\":2,\"action\":\"EXCLUDE\"}]";
  assertThrows(IllegalArgumentException.class,()->imports.confirmImport(file,actor,null,null,"CREATE_ONLY",exclusions,preview.previewHash(),false,scope));
  var first=imports.confirmImport(file,actor,null,null,"CREATE_ONLY",null,preview.previewHash(),false,scope);
  assertEquals("SUCCESS_WITH_PENDING",first.status());
  assertEquals(1,first.totalInserted());
  assertEquals(4,first.totalStaged());
  assertEquals(first.importId(),imports.confirmImport(file,actor,null,null,"CREATE_ONLY",null,preview.previewHash(),false,scope).importId());
  var history=imports.getImportHistoryDetail(actor,null,null,scope,UUID.fromString(first.importId()));
  assertTrue(history.resumable());
  assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM accounts WHERE email=?",Integer.class,trainer));
  assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM organizations WHERE code=?",Integer.class,companyCode));

  UUID approved=company();
  jdbc.update("UPDATE organizations SET tax_id=? WHERE id=?",taxId,approved);
  jdbc.update("""
    INSERT INTO organization_requests(id,tracking_code,business_name,ruc,city,district,contact_name,contact_email,
        contact_phone,status,approved_organization_id,legal_accepted)
    VALUES (?,?,?,?,?,?,?,?,?,'APROBADA',?,true)
    """,UUID.randomUUID(),"QA-"+approved.toString().substring(0,16),"Empresa sintética QA",taxId,"Lima","Lima","Contacto QA",
    "contact@example.test","",approved);
  var next=imports.previewImport(file,actor,null,null,null,scope);
  assertEquals(first.importId(),next.resumedBatchId());
  assertEquals("PENDING_TRAINER",next.sampleRowsBySheet().get("CLASES").getFirst().status());
  var second=imports.confirmImport(file,actor,null,null,"CREATE_ONLY",null,next.previewHash(),false,scope);
  assertEquals(first.importId(),second.importId());
  assertEquals(3,second.totalInserted());
  assertEquals(1,second.totalStaged());
  assertEquals("PENDIENTE_ACTIVACION",jdbc.queryForObject("SELECT status FROM accounts WHERE email=?",String.class,trainer));
  assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM member_access_invitations i JOIN accounts a ON a.id=i.account_id WHERE a.email=?",Integer.class,trainer));
  assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM gym_classes WHERE organization_id=?",Integer.class,approved));

  UUID aliasCollision=company();
  jdbc.update("UPDATE organizations SET code=?,tax_id=NULL WHERE id=?",companyCode,aliasCollision);
  assertEquals("ERROR",imports.previewImport(file,actor,null,null,null,scope).sampleRowsBySheet().get("CLASES").getFirst().status());
  assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM gym_classes WHERE organization_id=?",Integer.class,aliasCollision));
  jdbc.update("UPDATE organizations SET code=? WHERE id=?",aliasCollision.toString(),aliasCollision);

  UUID trainerId=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,trainer);
  staffAccounts.updateStatus(trainerId,new UpdateStaffStatusRequest("ACTIVO"),actor);
  var waitingForCredential=imports.previewImport(file,actor,null,null,null,scope).sampleRowsBySheet().get("CLASES").getFirst();
  assertEquals("PENDING_TRAINER",waitingForCredential.status(),()->"Synthetic fixture validation: "+waitingForCredential.issues());
  // Simulate possession verification after the independent recovery flow without contacting a provider.
  jdbc.update("UPDATE accounts SET must_change_password=false WHERE id=?",trainerId);
  var resumed=imports.previewImport(file,actor,null,null,null,scope);
  var complete=imports.confirmImport(file,actor,null,null,"CREATE_ONLY",null,resumed.previewHash(),false,scope);
  assertEquals("SUCCESS",complete.status());
  assertEquals(4,complete.totalInserted());
  assertEquals(1,complete.totalSkipped());
  assertEquals(0,complete.totalStaged());
  assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM gym_classes WHERE organization_id=?",Integer.class,approved));
  assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM plans WHERE organization_id=?",Integer.class,oldOrg));
 }

 @Test void globalValidationRejectsAnIndividualCompanyAndConfirmsOtherEligibleUnits() throws Exception {
  UUID good=company(),bad=company(),site=branch(good);
  String actor=account(good,site,"SUPER_ADMIN"),scope="GLOBAL_MULTIEMPRESA";
  byte[] empty=templates.generateWorkbook(DataImportTemplateService.TemplateVariant.EMPTY,new DataImportPolicy.Scope(true,true,null,null),List.of());
  byte[] bytes;
  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(empty));var out=new ByteArrayOutputStream()){
   row(wb,"PLANES",good.toString(),"Plan autorizado QA","","30","50.00","","");
   row(wb,"MIEMBROS",bad.toString(),site.toString(),"Persona","Sintética","PE","DNI","00008888","1991-01-01","","");
   wb.write(out);bytes=out.toByteArray();
  }
  var file=new MockMultipartFile("file","global-ajena-qa.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",bytes);
  var preview=imports.previewImport(file,actor,null,null,null,scope);
  assertTrue(preview.readyForImport());
  assertEquals(1,preview.invalidRecords());
  var result=imports.confirmImport(file,actor,null,null,"CREATE_ONLY",null,preview.previewHash(),false,scope);
  assertEquals("PARTIAL",result.status());
  assertEquals(1,result.totalInserted());
  assertEquals(1,result.totalErrors());
  assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM documents WHERE document_number='00008888'",Integer.class));
 }

 @Test
 @Transactional(propagation=Propagation.NOT_SUPPORTED)
 void aWriteFailureRollsBackOnlyItsCompanyAndConcurrentReplaysDoNotCreateAnotherPlan() throws Exception {
  UUID good=company(),bad=company(),site=branch(good);
  String actor=account(good,site,"SUPER_ADMIN"),scope="GLOBAL_MULTIEMPRESA";
  UUID actorId=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,actor);
  String planName="Plan concurrente QA "+good, failingPlan="Fallo de escritura QA "+bad, newBranch="qa-rollback";
  try {
   doThrow(new IllegalStateException("fallo sintético durante escritura")).when(planService).createPlan(
     argThat(request->request!=null&&failingPlan.equals(request.name())),eq(actor),eq(bad));
   byte[] empty=templates.generateWorkbook(DataImportTemplateService.TemplateVariant.EMPTY,new DataImportPolicy.Scope(true,true,null,null),List.of());
   byte[] bytes;
   try(var wb=WorkbookFactory.create(new ByteArrayInputStream(empty));var out=new ByteArrayOutputStream()){
    row(wb,"SEDES",bad.toString(),newBranch,"Sede rollback QA","Lima","Lima","Dirección sintética","","40");
    row(wb,"PLANES",bad.toString(),failingPlan,"","30","50.00","","");
    var extra=wb.getSheet("PLANES").createRow(2);
    String[] values={good.toString(),planName,"","30","50.00","",""};
    for(int i=0;i<values.length;i++) extra.createCell(i).setCellValue(values[i]);
    wb.write(out);bytes=out.toByteArray();
   }
   var file=new MockMultipartFile("file","global-concurrente-qa.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",bytes);
   var preview=imports.previewImport(file,actor,null,null,null,scope);
   assertTrue(preview.readyForImport());
   assertEquals(0,preview.invalidRecords());
   var start=new CountDownLatch(1);
   Callable<String> confirmation=()->{
    assertTrue(start.await(20,TimeUnit.SECONDS));
    try { return imports.confirmImport(file,actor,null,null,"CREATE_ONLY",null,preview.previewHash(),false,scope).importId(); }
    catch(com.gymvip.exception.ConflictException running) { return null; }
   };
   try(var executor=Executors.newFixedThreadPool(2)){
    var first=executor.submit(confirmation);
    var second=executor.submit(confirmation);
    start.countDown();
    String a=first.get(30,TimeUnit.SECONDS),b=second.get(30,TimeUnit.SECONDS);
    assertTrue(a!=null||b!=null);
    if(a!=null&&b!=null)assertEquals(a,b);
   }
   var saved=imports.confirmImport(file,actor,null,null,"CREATE_ONLY",null,preview.previewHash(),false,scope);
   assertEquals("PARTIAL",saved.status());
   assertEquals(1,saved.totalInserted());
   assertEquals(2,saved.totalErrors());
   assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM branches WHERE organization_id=? AND code=?",Integer.class,bad,newBranch));
   assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM plans WHERE organization_id=? AND name=?",Integer.class,good,planName));
  } finally {
   jdbc.update("DELETE FROM audit_events WHERE actor_email=?",actor);
   jdbc.update("DELETE FROM data_import_batches WHERE actor_id=?",actorId);
   jdbc.update("DELETE FROM account_roles WHERE account_id=?",actorId);
   jdbc.update("DELETE FROM accounts WHERE id=?",actorId);
   jdbc.update("DELETE FROM plan_versions WHERE plan_id IN (SELECT id FROM plans WHERE organization_id IN (?,?))",good,bad);
   jdbc.update("DELETE FROM plans WHERE organization_id IN (?,?)",good,bad);
   jdbc.update("DELETE FROM branches WHERE organization_id IN (?,?)",good,bad);
   jdbc.update("DELETE FROM organizations WHERE id IN (?,?)",good,bad);
  }
 }
 private void row(Workbook wb,String sheet,String...values){var row=wb.getSheet(sheet).createRow(1);for(int i=0;i<values.length;i++)row.createCell(i).setCellValue(values[i]);}
 private UUID company(){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO organizations(id,code,name) VALUES(?,?,?)",id,id.toString(),"Empresa importación QA");return id;}
 private UUID branch(UUID org){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES(?,?,?,?)",id,org,id.toString(),"Sede QA");return id;}
 private String account(UUID org,UUID branch,String role){UUID id=UUID.randomUUID();String email=id+"@example.test";jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id) VALUES(?,?,?,?,?)",id,email,"unused",org,branch);jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)",id,role);return email;}
}
