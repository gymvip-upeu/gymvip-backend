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
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.DataImportDtos.*;
import com.gymvip.security.PermissionCatalog;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doThrow;

/** PostgreSQL only in CI; no provider sends. Exercises real import writes and tenant enforcement. */
@SpringBootTest(properties="app.member-access.email-enabled=false") @AutoConfigureMockMvc @Transactional
class ScopedDataImportIntegrationTest {
 @Autowired DataImportService imports; @Autowired DataImportTemplateService templates; @Autowired JdbcTemplate jdbc;
 @Autowired MockMvc mvc;
 @Autowired ObjectMapper json;
 @Autowired com.gymvip.repository.SaasPlatformRepository platform;
 @Autowired Clock clock;
 @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager entities;
 @Autowired AccountService staffAccounts;
 @MockitoBean DataImportFailureAudit failureAudit;
 @MockitoSpyBean PlanService planService;
 @ParameterizedTest
 @ValueSource(strings={"SUPER_ADMIN","ADMIN_EMPRESA","ADMIN","GERENTE_GENERAL","GERENTE","GERENTE_SEDE"})
 void eachAuthorizedRoleCanValidateCorrectDownloadConfirmReplayAndReadOnlyItsSelectedBatch(String role) throws Exception {
  UUID org=company(),site=branch(org),anotherSite=branch(org),foreign=company(),foreignSite=branch(foreign);
  String actor=account(org,site,role),document=String.format(Locale.ROOT,"%08d",Math.floorMod(UUID.randomUUID().getLeastSignificantBits(),100_000_000L));
  var auth=apiUser(actor,role);
  byte[] template=mvc.perform(get("/api/v1/data-import/templates/empty").with(auth)
    .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE"))
    .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
    .andReturn().getResponse().getContentAsByteArray();
  byte[] bytes;
  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(template));var out=new ByteArrayOutputStream()){
   String context=sheetText(wb.getSheet("00_CONTEXTO"));
   assertTrue(context.contains(org.toString()));assertTrue(context.contains(site.toString()));
   assertFalse(context.contains(foreign.toString()));assertFalse(context.contains(anotherSite.toString()));
   row(wb,"MIEMBROS",org.toString(),site.toString(),"Persona","QA","Atlantis","DNI",document,"1990-01-01","","");
   wb.write(out);bytes=out.toByteArray();
  }
  var file=new MockMultipartFile("file","roles-qa.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",bytes);
  String initialBody=mvc.perform(multipart("/api/v1/data-import/preview").file(file).with(auth)
    .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE"))
    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
  var initial=json.readValue(initialBody,DataImportPreviewResponse.class);assertFalse(initial.readyForImport());
  assertEquals("INVALID_COUNTRY_CODE",initial.sampleRowsBySheet().get("MIEMBROS").getFirst().diagnostics().getFirst().code());
  String decisions="[{\"sheetName\":\"MIEMBROS\",\"rowNumber\":2,\"action\":\"CORRECT\",\"fieldOverrides\":{\"pais\":\"PE\"}}]";
  var corrected=json.readValue(mvc.perform(multipart("/api/v1/data-import/preview").file(file).with(auth)
    .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE").param("decisions",decisions))
    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),DataImportPreviewResponse.class);
  assertTrue(corrected.readyForImport());assertNotEquals(initial.previewHash(),corrected.previewHash());
  assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM documents WHERE document_number=?",Integer.class,document));
  mvc.perform(multipart("/api/v1/data-import/corrected-workbook").file(file).with(auth)
    .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE")
    .param("decisions",decisions).param("previewHash",initial.previewHash())).andExpect(status().isBadRequest());
  byte[] download=mvc.perform(multipart("/api/v1/data-import/corrected-workbook").file(file).with(auth)
    .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE")
    .param("decisions",decisions).param("previewHash",corrected.previewHash()))
    .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
    .andExpect(content().contentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
    .andReturn().getResponse().getContentAsByteArray();
  var parsed=DataImportServiceWorkbook.read(new MockMultipartFile("file","corrected.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",download));
  assertEquals("PE",parsed.rows().getFirst().data().get("pais"));assertEquals(document,parsed.rows().getFirst().data().get("numero_documento"));
  String batch=null;
  for(int attempt=0;attempt<2;attempt++){
   var result=json.readValue(mvc.perform(multipart("/api/v1/data-import/confirm").file(file).with(auth)
     .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE").param("mode","CREATE_ONLY")
     .param("decisions",decisions).param("previewHash",corrected.previewHash()).param("sendInvitations","false"))
     .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),DataImportResultResponse.class);
   assertEquals("SUCCESS",result.status());assertEquals(1,result.totalInserted());
   if(batch==null)batch=result.importId();else assertEquals(batch,result.importId());
  }
  assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM documents WHERE document_number=?",Integer.class,document));
  assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM clients c JOIN documents d ON d.client_id=c.id WHERE d.document_number=? AND c.branch_id=? AND c.account_id IS NULL AND NOT c.consent_app AND NOT c.consent_whatsapp",Integer.class,document,site));
  var detail=json.readValue(mvc.perform(get("/api/v1/data-import/history/"+batch).with(auth)
    .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE"))
    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),ImportHistoryDetail.class);
  assertEquals(batch,detail.id());assertEquals("SEDE",detail.scope());assertFalse(detail.resumable());
  var history=json.readValue(mvc.perform(get("/api/v1/data-import/history").with(auth)
    .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE"))
    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),ImportHistoryItem[].class);
  String ownBatch=batch;assertTrue(Arrays.stream(history).anyMatch(item->ownBatch.equals(item.id())));
  mvc.perform(get("/api/v1/data-import/history/"+batch).with(auth).param("organizationId",org.toString())
    .param("branchId",anotherSite.toString()).param("scope","SEDE"))
    .andExpect(role.equals("GERENTE_SEDE")?status().isForbidden():status().isNotFound());
  mvc.perform(get("/api/v1/data-import/templates/empty").with(auth).param("organizationId",org.toString())
    .param("branchId",foreignSite.toString()).param("scope","SEDE")).andExpect(status().isForbidden());
 }

 @ParameterizedTest
 @ValueSource(strings={"SUPER_ADMIN","ADMIN_EMPRESA","ADMIN","GERENTE_GENERAL","GERENTE","GERENTE_SEDE"})
 void authorizedImportRoleCannotUseItsWorkbookToDelegatePlatformRoleOrWriteAnotherCompany(String role) throws Exception {
  UUID org=company(),site=branch(org),foreign=company();String actor=account(org,site,role),target=UUID.randomUUID()+"@example.test";
  byte[] bytes;
  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(imports.getTemplate("empty",actor,org,site,"SEDE")));var out=new ByteArrayOutputStream()){
   row(wb,"PERSONAL",foreign.toString(),site.toString(),target,"Persona","QA","SUPER_ADMIN","");wb.write(out);bytes=out.toByteArray();
  }
  var file=new MockMultipartFile("file","forbidden-role-qa.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",bytes);
  var preview=json.readValue(mvc.perform(multipart("/api/v1/data-import/preview").file(file).with(apiUser(actor,role))
    .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE"))
    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),DataImportPreviewResponse.class);
  assertFalse(preview.readyForImport());assertTrue(preview.invalidRecords()>0);
  mvc.perform(multipart("/api/v1/data-import/confirm").file(file).with(apiUser(actor,role))
    .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE").param("previewHash",preview.previewHash()))
    .andExpect(status().isBadRequest());
  assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM accounts WHERE email=?",Integer.class,target));
 }

 @ParameterizedTest
 @ValueSource(strings={"RECEPCION","CAJERO","INVENTARIO","ENTRENADOR","AUDITOR_EMPRESA","AUDITOR","CONTADOR","SOPORTE_PLATAFORMA","CLIENTE","RECURSOS_HUMANOS"})
 void lessPrivilegedRolesAreRejectedByEveryDirectImportApi(String role) throws Exception {
  UUID org=company(),site=branch(org);String actor=account(org,site,role);var auth=apiUser(actor,role);
  var file=new MockMultipartFile("file","roles-denied-qa.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    templates.generateWorkbook(DataImportTemplateService.TemplateVariant.EMPTY,new DataImportPolicy.Scope(false,false,org,site),List.of()));
  for(String path:List.of("/scopes","/templates/empty","/history","/history/"+UUID.randomUUID()))
   mvc.perform(get("/api/v1/data-import"+path).with(auth).param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE"))
     .andExpect(status().isForbidden());
  for(String action:List.of("preview","corrected-workbook","confirm"))
   mvc.perform(multipart("/api/v1/data-import/"+action).file(file).with(auth).param("organizationId",org.toString()).param("branchId",site.toString())
     .param("scope","SEDE").param("previewHash","0".repeat(64)).param("sendInvitations","false"))
     .andExpect(status().isForbidden());
  assertThrows(org.springframework.security.access.AccessDeniedException.class,()->imports.previewImport(file,actor,org,site,null,"SEDE"));
 }

 private org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.UserRequestPostProcessor apiUser(String actor,String role){
  return user(actor).roles(PermissionCatalog.compatibleRoles(Set.of(role)).toArray(String[]::new));
 }
 private String sheetText(Sheet sheet){
  var text=new StringBuilder();var formatter=new DataFormatter();for(Row row:sheet)for(Cell cell:row)text.append(formatter.formatCellValue(cell)).append('\n');return text.toString();
 }

 @ParameterizedTest
 @ValueSource(strings={"ADMIN_EMPRESA","ADMIN","GERENTE_GENERAL","GERENTE","AUDITOR_EMPRESA","AUDITOR"})
 void portabilityForLegacyCorporateAccountDerivesItsRealBranchCompanyAndNeverDefaultsToAnother(String role) throws Exception {
  UUID org=company(),site=branch(org);String actor=account(org,site,role);
  jdbc.update("UPDATE accounts SET organization_id=NULL WHERE email=?",actor);entities.clear();
  var response=json.readTree(mvc.perform(get("/api/v1/platform/export/organization/"+org).with(apiUser(actor,role)))
    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  assertEquals(org.toString(),response.path("organization").path("id").asText());
  mvc.perform(get("/api/v1/platform/export/organization/"+com.gymvip.security.TenantScopeResolver.DEFAULT_ORG_ID).with(apiUser(actor,role)))
    .andExpect(status().isForbidden());
  jdbc.update("UPDATE accounts SET primary_branch_id=NULL WHERE email=?",actor);entities.clear();
  mvc.perform(get("/api/v1/platform/export/organization/"+org).with(apiUser(actor,role))).andExpect(status().isForbidden());
 }
 @Test void portabilityPlatformUsesExplicitTargetWithoutPersonalCompanyAndNeverImplicitDefault() throws Exception {
  UUID org=company(),site=branch(org);String actor=account(org,site,"SUPER_ADMIN");
  jdbc.update("UPDATE accounts SET organization_id=NULL,primary_branch_id=NULL WHERE email=?",actor);
  var response=json.readTree(mvc.perform(get("/api/v1/platform/export/organization/"+org).with(apiUser(actor,"SUPER_ADMIN")))
    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  assertEquals(org.toString(),response.path("organization").path("id").asText());
  var rejected=assertThrows(org.springframework.dao.InvalidDataAccessApiUsageException.class,()->platform.exportOrganizationPortableSummary(null,actor));
  assertInstanceOf(IllegalArgumentException.class,rejected.getCause());
 }
 @ParameterizedTest
 @ValueSource(strings={"SUPER_ADMIN","ADMIN_EMPRESA","ADMIN","GERENTE_GENERAL","GERENTE","AUDITOR_EMPRESA","AUDITOR"})
 void existingPortableJsonIsACompanyScopedSummaryAndDoesNotBecomeAFullDatabaseExport(String role) throws Exception {
  UUID org=company(),site=branch(org),foreign=company();branch(foreign);String actor=account(org,site,role);
  var result=json.readTree(mvc.perform(get("/api/v1/platform/export/organization/"+org).with(apiUser(actor,role)))
    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
  assertEquals(org.toString(),result.path("organization").path("id").asText());assertEquals(1,result.path("branches").size());
  assertTrue(result.has("commissionLedger"));assertTrue(result.has("commissionLedgerCount"));
  assertFalse(result.has("clients"));assertFalse(result.has("memberships"));assertFalse(result.has("accounts"));assertFalse(result.has("licenses"));
  assertFalse(result.toString().contains(foreign.toString()));
  mvc.perform(get("/api/v1/platform/export/organization/"+foreign).with(apiUser(actor,role)))
    .andExpect(role.equals("SUPER_ADMIN")?status().isOk():status().isForbidden());
 }
 @ParameterizedTest
 @ValueSource(strings={"SUPER_ADMIN","ADMIN_EMPRESA","ADMIN","GERENTE_GENERAL","GERENTE","GERENTE_SEDE","AUDITOR_EMPRESA","AUDITOR","CONTADOR"})
 void existingReportExportsAreXlsxAndPdfWithRealSelectedBranchCounts(String role) throws Exception {
  UUID org=company(),site=branch(org),sibling=branch(org),foreign=company(),foreignSite=branch(foreign);String actor=account(org,site,role);
  exportClient(site,"Permitido");exportClient(sibling,"OtraSede");exportClient(foreignSite,"Ajeno");
  String day=LocalDate.now(clock.withZone(ZoneId.of("America/Lima"))).toString();
  byte[] xlsx=mvc.perform(get("/api/v1/reports/export").with(apiUser(actor,role)).param("organizationId",org.toString()).param("branchId",site.toString())
    .param("from",day).param("to",day).param("metrics","memberRegistrations").param("format","xlsx"))
    .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andReturn().getResponse().getContentAsByteArray();
  try(var workbook=WorkbookFactory.create(new ByteArrayInputStream(xlsx))){assertEquals(1d,workbook.getSheet("Metricas").getRow(1).getCell(1).getNumericCellValue());}
  byte[] pdf=mvc.perform(get("/api/v1/reports/export").with(apiUser(actor,role)).param("organizationId",org.toString()).param("branchId",site.toString())
    .param("from",day).param("to",day).param("metrics","memberRegistrations").param("format","pdf"))
    .andExpect(status().isOk()).andExpect(content().contentType("application/pdf")).andReturn().getResponse().getContentAsByteArray();
  try(var document=Loader.loadPDF(pdf)){assertTrue(new PDFTextStripper().getText(document).contains("Socios registrados: 1"));}
  mvc.perform(get("/api/v1/reports/export").with(apiUser(actor,role)).param("organizationId",org.toString()).param("branchId",foreignSite.toString())
    .param("from",day).param("to",day).param("metrics","memberRegistrations").param("format","xlsx")).andExpect(status().isForbidden());
  mvc.perform(get("/api/v1/reports/export").with(apiUser(actor,role)).param("organizationId",org.toString()).param("branchId",site.toString())
    .param("from",day).param("to",day).param("metrics","memberRegistrations").param("format","csv")).andExpect(status().isBadRequest());
 }
 @ParameterizedTest
 @ValueSource(strings={"SUPER_ADMIN","ADMIN_EMPRESA","ADMIN","GERENTE_GENERAL","GERENTE","GERENTE_SEDE"})
 void existingAttendanceCsvContainsOnlyTheSelectedBranch(String role) throws Exception {
  UUID org=company(),site=branch(org),sibling=branch(org),foreign=company(),foreignSite=branch(foreign);String actor=account(org,site,role);
  UUID visible=exportClient(site,"Permitido"),other=exportClient(sibling,"OtraSede"),outsider=exportClient(foreignSite,"Ajeno");
  LocalDate day=LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));
  for(UUID client:List.of(visible,other,outsider))jdbc.update("INSERT INTO member_attendance(id,client_id,attendance_date,checked_at_utc,recorded_by) VALUES (?,?,?,?,'qa')",
    UUID.randomUUID(),client,day,java.sql.Timestamp.from(clock.instant()));
  String csv=mvc.perform(get("/api/v1/attendance/agenda/export").accept("text/csv").with(apiUser(actor,role)).param("organizationId",org.toString()).param("branchId",site.toString())
    .param("from",day.toString()).param("to",day.toString()).param("method","MANUAL").param("status","APROBADO"))
    .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("text/csv")).andReturn().getResponse().getContentAsString();
  assertTrue(csv.contains("Permitido"));assertFalse(csv.contains("OtraSede"));assertFalse(csv.contains("Ajeno"));assertEquals(2,csv.lines().count());
  mvc.perform(get("/api/v1/attendance/agenda/export").accept("text/csv").with(apiUser(actor,role)).param("organizationId",org.toString()).param("branchId",foreignSite.toString()))
    .andExpect(status().isForbidden());
 }
 @ParameterizedTest
 @ValueSource(strings={"RECEPCION","CAJERO","INVENTARIO","ENTRENADOR","SOPORTE_PLATAFORMA","CLIENTE"})
 void restrictedRolesCannotCallAnyExistingCompanyReportOrAttendanceExporter(String role) throws Exception {
  UUID org=company(),site=branch(org);String actor=account(org,site,role),day=LocalDate.now(clock.withZone(ZoneId.of("America/Lima"))).toString();
  mvc.perform(get("/api/v1/platform/export/organization/"+org).with(apiUser(actor,role))).andExpect(status().isForbidden());
  mvc.perform(get("/api/v1/reports/export").with(apiUser(actor,role)).param("organizationId",org.toString()).param("branchId",site.toString())
    .param("from",day).param("to",day).param("metrics","attendance").param("format","xlsx")).andExpect(status().isForbidden());
  mvc.perform(get("/api/v1/attendance/agenda/export").accept("text/csv").with(apiUser(actor,role)).param("organizationId",org.toString()).param("branchId",site.toString())).andExpect(status().isForbidden());
 }
 private UUID exportClient(UUID site,String name){
  UUID id=UUID.randomUUID();jdbc.update("INSERT INTO clients(id,first_name,last_name,birth_date,member_code,branch_id,created_at) VALUES (?,?,?,DATE '1990-01-01',?,?,?)",
    id,name,"QA","QA-"+id.toString().substring(0,8),site,java.sql.Timestamp.from(clock.instant()));return id;
 }
 @ParameterizedTest
 @ValueSource(strings={"ADMIN_EMPRESA","ADMIN","GERENTE_GENERAL","GERENTE","GERENTE_SEDE"})
 void legacyNullOrganizationCanImportOnlyItsPersistedBranchCompanyAndNeverUsesDefaultCompany(String role) throws Exception {
  UUID org=company(),site=branch(org);String actor=account(org,site,role);var auth=apiUser(actor,role);
  jdbc.update("UPDATE accounts SET organization_id=NULL WHERE email=?",actor);entities.clear();
  String document=String.format(Locale.ROOT,"%08d",Math.floorMod(UUID.randomUUID().getLeastSignificantBits(),100_000_000L));
  byte[] bytes;
  try(var workbook=WorkbookFactory.create(new ByteArrayInputStream(imports.getTemplate("empty",actor,org,site,"SEDE")));var out=new ByteArrayOutputStream()){
   row(workbook,"MIEMBROS",org.toString(),site.toString(),"Persona","Legada QA","PE","DNI",document,"1990-01-01","","");workbook.write(out);bytes=out.toByteArray();
  }
  var file=new MockMultipartFile("file","legacy-company-qa.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",bytes);
  var preview=json.readValue(mvc.perform(multipart("/api/v1/data-import/preview").file(file).with(auth)
    .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE"))
    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),DataImportPreviewResponse.class);
  assertTrue(preview.readyForImport());
  byte[] corrected=mvc.perform(multipart("/api/v1/data-import/corrected-workbook").file(file).with(auth)
    .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE").param("previewHash",preview.previewHash()))
    .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
  assertEquals(document,DataImportServiceWorkbook.read(new MockMultipartFile("file","legacy-corrected.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",corrected)).rows().getFirst().data().get("numero_documento"));
  var result=json.readValue(mvc.perform(multipart("/api/v1/data-import/confirm").file(file).with(auth)
    .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE").param("previewHash",preview.previewHash()).param("sendInvitations","false"))
    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),DataImportResultResponse.class);
  assertEquals(1,result.totalInserted());
  for(String action:List.of("preview","corrected-workbook","confirm"))
   mvc.perform(multipart("/api/v1/data-import/"+action).file(file).with(auth)
     .param("organizationId",com.gymvip.security.TenantScopeResolver.DEFAULT_ORG_ID.toString()).param("scope","EMPRESA").param("previewHash",preview.previewHash()))
     .andExpect(status().isForbidden());
  jdbc.update("UPDATE accounts SET primary_branch_id=NULL WHERE email=?",actor);entities.clear();
  for(String action:List.of("preview","corrected-workbook","confirm"))
   mvc.perform(multipart("/api/v1/data-import/"+action).file(file).with(auth)
     .param("organizationId",org.toString()).param("branchId",site.toString()).param("scope","SEDE").param("previewHash",preview.previewHash()))
     .andExpect(status().isForbidden());
  assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM clients c JOIN documents d ON d.client_id=c.id WHERE d.document_number=? AND c.branch_id=?",Integer.class,document,site));
 }
 @Test void inventoryOpeningUsesOnlyTheSelectedBranchAndReplaysWithoutAddingStock() throws Exception {
  UUID org=company(),site=branch(org),sibling=branch(org);
  String actor=account(org,site,"GERENTE_SEDE"),barcode="0000123";
  UUID product=stockProduct(site,barcode),otherProduct=stockProduct(sibling,barcode);
  String route="/api/v1/data-import/templates/empty";
  var auth=apiUser(actor,"GERENTE_SEDE");
  byte[] template=mvc.perform(get(route).with(auth).param("dataset","INVENTARIO").param("scope","SEDE"))
      .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
  byte[] bytes;
  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(template));var out=new ByteArrayOutputStream()){
   assertNull(wb.getSheet("PERSONAL"));assertNotNull(wb.getSheet("INVENTARIO"));
   row(wb,"INVENTARIO",org.toString(),site.toString(),barcode,"15");
   wb.write(out);bytes=out.toByteArray();
  }
  var file=new MockMultipartFile("file","inventario.xlsx","application/octet-stream",bytes);
  var preview=imports.previewImport(file,actor,org,site,null,"SEDE");
  assertTrue(preview.readyForImport());
  for(int replay=0;replay<2;replay++) {
   var result=imports.confirmImport(file,actor,org,site,"CREATE_ONLY",null,preview.previewHash(),false,"SEDE");
   assertEquals("SUCCESS",result.status());assertEquals(1,result.totalInserted());
  }
  assertEquals(15,jdbc.queryForObject("SELECT stock FROM supplements WHERE id=?",Integer.class,product));
  assertEquals(0,jdbc.queryForObject("SELECT stock FROM supplements WHERE id=?",Integer.class,otherProduct));
  assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM supplement_stock_movements WHERE supplement_id=? AND actor=?",Integer.class,product,actor));
  assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM inventory_movements WHERE supplement_id=? AND branch_id=? AND movement_type='INICIAL'",Integer.class,product,site));
  // A separate batch cannot initialize an exhausted product with a prior movement.
  jdbc.update("UPDATE supplements SET stock=0 WHERE id=?",product);
  String secondActor=account(org,site,"ADMIN_EMPRESA");
  var reviewed=imports.previewImport(file,secondActor,org,site,null,"SEDE");
  assertEquals(1,reviewed.sheetSummaries().stream().filter(sheet->sheet.sheetName().equals("INVENTARIO")).findFirst().orElseThrow().existingRows());
  var skipped=imports.confirmImport(file,secondActor,org,site,"CREATE_ONLY",null,reviewed.previewHash(),false,"SEDE");
  assertEquals(0,skipped.totalInserted());assertEquals(1,skipped.totalSkipped());
  assertEquals(0,jdbc.queryForObject("SELECT stock FROM supplements WHERE id=?",Integer.class,product));

  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(template));var out=new ByteArrayOutputStream()){
   row(wb,"INVENTARIO",org.toString(),sibling.toString(),barcode,"3");wb.write(out);
   var foreign=new MockMultipartFile("file","otra-sede.xlsx","application/octet-stream",out.toByteArray());
   assertFalse(imports.previewImport(foreign,actor,org,site,null,"SEDE").readyForImport());
  }
  stockProduct(site,barcode);
  var ambiguous=imports.previewImport(file,account(org,site,"ADMIN_EMPRESA"),org,site,null,"SEDE");
  assertFalse(ambiguous.readyForImport());assertEquals(1,ambiguous.invalidRecords());
 }

 private UUID stockProduct(UUID site,String barcode) {
  UUID id=UUID.randomUUID();
  jdbc.update("""
    INSERT INTO supplements(id,branch_id,barcode,name,brand,category,presentation,net_content,description,
                           price_pen,availability,created_at_utc,updated_at_utc)
    VALUES(?,?,?,?,'Marca QA','OTROS','Unidad','1','Prueba',1,'AGOTADO',NOW(),NOW())
    """,id,site,barcode,id.toString());
  return id;
 }

 @Test void importsACompanyWorkspaceWithoutInventingConsentOrPublication() throws Exception {
  UUID org=company(),other=company(),branch=branch(org);String code=org.toString(),branchCode=branch.toString();
  String actor=account(org,branch,"ADMIN_EMPRESA"),trainer=account(org,branch,"ENTRENADOR");
  LocalDate classDay=LocalDate.now(ZoneId.of("America/Lima")).plusDays(10);
  scheduledTrainerShift(trainer,classDay);
  byte[] empty=templates.generateWorkbook(DataImportTemplateService.TemplateVariant.EMPTY,new DataImportPolicy.Scope(false,true,org,null),List.of());
  byte[] bytes;
  String member=UUID.randomUUID()+"@example.test",staff=UUID.randomUUID()+"@example.test";
  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(empty));var out=new ByteArrayOutputStream()) {
   row(wb,"SEDES",code,"nueva","Sede importada","Lima","Centro","Dirección QA","","50");
   row(wb,"PERSONAL",code,branchCode,staff,"Ana","Prueba","RECEPCION","");
   row(wb,"MIEMBROS",code,branchCode,"Nombre","Apellido","PE","DNI","00000991","1990-01-01","",member);
   row(wb,"PLANES",code,"Plan QA "+org,"Plan de prueba","30","100.00","","Condiciones de prueba");
   row(wb,"CLASES",code,branchCode,"Clase QA","FUNCIONAL",trainer,classDay+"T18:00","60","20");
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
  LocalDate classDay=LocalDate.now(ZoneId.of("America/Lima")).plusDays(30);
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
   row(wb,"CLASES",companyCode,siteCode,"Clase sintética","FUNCIONAL",trainer,classDay+"T18:00","60","20");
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

  UUID approved=company(), caseId=UUID.randomUUID(), batch=UUID.fromString(first.importId());
  UUID reviewer=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,actor);
  jdbc.update("UPDATE organizations SET tax_id=? WHERE id=?",taxId,approved);
  jdbc.update("""
    INSERT INTO organization_requests(id,tracking_code,business_name,ruc,city,district,contact_name,contact_email,
        contact_phone,status,approved_organization_id,legal_accepted,contact_authorized_by,contact_authorized_at)
    VALUES (?,?,?,?,?,?,?,?,?,'APROBADA',?,true,?,NOW())
    """,caseId,"QA-"+approved.toString().substring(0,16),"Empresa sintética QA",taxId,"Lima","Lima","Contacto QA",
    "contact@example.test","",approved,reviewer);
  // Historical material without a link retains the single approved-RUC resume behavior.
  jdbc.update("UPDATE data_import_company_staging SET link_required=false WHERE batch_id=?",batch);
  assertEquals("PENDING_TRAINER",imports.previewImport(file,actor,null,null,null,scope)
          .sampleRowsBySheet().get("CLASES").getFirst().status());
  jdbc.update("UPDATE data_import_company_staging SET link_required=true WHERE batch_id=?",batch);
  assertEquals("PENDING_APPROVAL",imports.previewImport(file,actor,null,null,null,scope)
          .sampleRowsBySheet().get("CLASES").getFirst().status());
  String linkUrl="/api/v1/data-import/batches/"+batch+"/companies/"+companyCode+"/link";
  String input=json.writeValueAsString(Map.of("companyRequestId",caseId));
  mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(linkUrl)
          .with(apiUser(employee,"ADMIN_EMPRESA")).contentType("application/json").content(input)).andExpect(status().isForbidden());
  mvc.perform(get(linkUrl).with(apiUser(actor,"SUPER_ADMIN"))).andExpect(status().isOk())
          .andExpect(header().string("Cache-Control","no-store"))
          .andExpect(jsonPath("$.ruc").value(taxId))
          .andExpect(jsonPath("$.status").value("UNLINKED"));
  for(int attempt=0;attempt<2;attempt++){
      mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(linkUrl)
              .with(apiUser(actor,"SUPER_ADMIN")).contentType("application/json").content(input))
              .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("WAITING_ACTIVATION"));
  }
  // MockMvc shares the test transaction. Flush the JPA audit insert before checking it through JDBC.
  entities.flush();
  assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE action='LINK_IMPORT_COMPANY' AND entity_id=?",
          Integer.class,batch.toString()));
  assertEquals(caseId,jdbc.queryForObject("SELECT company_request_id FROM data_import_company_staging WHERE batch_id=?",
          UUID.class,batch));
  assertEquals("PENDING_APPROVAL",imports.previewImport(file,actor,null,null,null,scope)
          .sampleRowsBySheet().get("CLASES").getFirst().status());
  jdbc.update("UPDATE organization_requests SET status='ACTIVADA',contact_activated_at=NOW() WHERE id=?",caseId);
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
  scheduledTrainerShift(trainer,classDay);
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

 @Test void correctionsAreRevalidatedHashBoundScopedAndExportedWithoutReassigningIdentity() throws Exception {
  UUID org=company(),site=branch(org);String actor=account(org,site,"SUPER_ADMIN"),scope="GLOBAL_MULTIEMPRESA";
  byte[] bytes;
  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(templates.generateWorkbook(DataImportTemplateService.TemplateVariant.EMPTY,new DataImportPolicy.Scope(true,true,null,null),List.of())));var out=new ByteArrayOutputStream()) {
   row(wb,"MIEMBROS",org.toString(),site.toString(),"Persona","Sintética","Atlantis","DNI","00008765","1990-01-01","","");
   wb.write(out);bytes=out.toByteArray();
  }
  var file=new MockMultipartFile("file","correction-qa.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",bytes);
  var initial=imports.previewImport(file,actor,null,null,null,scope);
  assertFalse(initial.readyForImport());
  assertEquals("INVALID_COUNTRY_CODE",initial.sampleRowsBySheet().get("MIEMBROS").getFirst().diagnostics().getFirst().code());
  String choices="[{\"sheetName\":\"MIEMBROS\",\"rowNumber\":2,\"action\":\"CORRECT\",\"fieldOverrides\":{\"pais\":\"PE\"}}]";
  var corrected=imports.previewImport(file,actor,null,null,choices,scope);
  assertTrue(corrected.readyForImport());assertNotEquals(initial.previewHash(),corrected.previewHash());
  assertThrows(IllegalArgumentException.class,()->imports.confirmImport(file,actor,null,null,"CREATE_ONLY",choices,initial.previewHash(),false,scope));
  assertThrows(IllegalArgumentException.class,()->imports.correctedWorkbook(file,actor,null,null,choices,initial.previewHash(),scope));
  String forbidden=choices.replace("\"pais\":\"PE\"","\"empresa_codigo\":\"another-company\"");
  assertThrows(IllegalArgumentException.class,()->imports.previewImport(file,actor,null,null,forbidden,scope));
  byte[] exported=imports.correctedWorkbook(file,actor,null,null,choices,corrected.previewHash(),scope);
  var parsed=DataImportServiceWorkbook.read(new MockMultipartFile("file","corrected.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",exported));
  assertEquals("PE",parsed.rows().getFirst().data().get("pais"));assertEquals("00008765",parsed.rows().getFirst().data().get("numero_documento"));
  var imported=imports.confirmImport(file,actor,null,null,"CREATE_ONLY",choices,corrected.previewHash(),false,scope);
  assertEquals(1,imported.totalInserted());
  assertEquals(imported.importId(),imports.confirmImport(file,actor,null,null,"CREATE_ONLY",choices,corrected.previewHash(),false,scope).importId());
  assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM documents WHERE country_code='PE' AND document_number='00008765'",Integer.class));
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
 private void scheduledTrainerShift(String trainerEmail,LocalDate day){
  assertEquals(1,jdbc.update("""
    INSERT INTO staff_shifts(id,account_id,branch_id,shift_date,start_time,end_time,status,notes)
    SELECT ?,id,primary_branch_id,?,TIME '18:00',TIME '19:00','PROGRAMADO','Turno sintético para clase importada'
    FROM accounts WHERE email=?
    """,UUID.randomUUID(),day,trainerEmail));
 }
 private UUID branch(UUID org){UUID id=UUID.randomUUID();jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES(?,?,?,?)",id,org,id.toString(),"Sede QA");return id;}
 private String account(UUID org,UUID branch,String role){UUID id=UUID.randomUUID();String email=id+"@example.test";jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id) VALUES(?,?,?,?,?)",id,email,"unused",org,branch);jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)",id,role);return email;}
}
