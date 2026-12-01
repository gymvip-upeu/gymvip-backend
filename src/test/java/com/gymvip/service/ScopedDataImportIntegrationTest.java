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
import org.apache.poi.ss.usermodel.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import java.io.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** PostgreSQL only in CI; no provider sends. Exercises real import writes and tenant enforcement. */
@SpringBootTest(properties="app.member-access.email-enabled=false") @Transactional
class ScopedDataImportIntegrationTest {
 @Autowired DataImportService imports; @Autowired DataImportTemplateService templates; @Autowired JdbcTemplate jdbc;
 @MockitoBean DataImportFailureAudit failureAudit;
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
 private void row(Workbook wb,String sheet,String...values){var row=wb.getSheet(sheet).createRow(1);for(int i=0;i<values.length;i++)row.createCell(i).setCellValue(values[i]);}
 private UUID company(){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO organizations(id,code,name) VALUES(?,?,?)",id,id.toString(),"Empresa importación QA");return id;}
 private UUID branch(UUID org){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES(?,?,?,?)",id,org,id.toString(),"Sede QA");return id;}
 private String account(UUID org,UUID branch,String role){UUID id=UUID.randomUUID();String email=id+"@example.test";jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id) VALUES(?,?,?,?,?)",id,email,"unused",org,branch);jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)",id,role);return email;}
}
