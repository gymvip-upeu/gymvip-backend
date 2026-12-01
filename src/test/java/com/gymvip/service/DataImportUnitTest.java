package com.gymvip.service;
import com.gymvip.service.DataImportTemplateService;
import com.gymvip.model.DataImportPolicy;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.usermodel.CellType;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DataImportUnitTest {
 private final DataImportTemplateService templates=new DataImportTemplateService();
 private final UUID org=UUID.randomUUID(),branch=UUID.randomUUID();
 private final List<Map<String,Object>> context=List.of(Map.of("empresa_codigo","empresa-a","empresa","Empresa A","sede_codigo","sede-a","sede","Sede A"));
 @Test void allVariantsDescribeTheCurrentHierarchyWithoutPasswords() throws Exception {
  for(var variant:DataImportTemplateService.TemplateVariant.values()) try(var wb=WorkbookFactory.create(new ByteArrayInputStream(templates.generateWorkbook(variant,new DataImportPolicy.Scope(true,true,null,null),context)))) {
   for(String sheet:List.of("00_INSTRUCCIONES","00_CONTEXTO","EMPRESAS","SEDES","PERSONAL","MIEMBROS","PLANES","CLASES","PERFIL_COMERCIAL")) assertNotNull(wb.getSheet(sheet),sheet);
   for(var cell:wb.getSheet("PERSONAL").getRow(0)) assertFalse(cell.getStringCellValue().toLowerCase().contains("password"));
  }
 }
 @Test void branchTemplateCannotOfferCompanyWrites() throws Exception {
  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(templates.generateWorkbook(DataImportTemplateService.TemplateVariant.EMPTY,new DataImportPolicy.Scope(false,false,org,branch),context)))) {
   for(String forbidden:List.of("EMPRESAS","SEDES","PLANES","PERFIL_COMERCIAL")) assertNull(wb.getSheet(forbidden));
   assertNotNull(wb.getSheet("MIEMBROS"));assertNotNull(wb.getSheet("CLASES"));
  }
 }
 @Test void companyTemplateNeverOffersGlobalCompanyProvisioning() throws Exception {
  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(templates.generateWorkbook(DataImportTemplateService.TemplateVariant.EMPTY,new DataImportPolicy.Scope(false,true,org,null),context)))) {
   assertNull(wb.getSheet("EMPRESAS"));assertNotNull(wb.getSheet("SEDES"));assertNotNull(wb.getSheet("PERSONAL"));
   assertEquals("empresa-a",wb.getSheet("00_CONTEXTO").getRow(1).getCell(0).getStringCellValue());
  }
 }
 @Test void examplesKeepDniLeadingZerosAsText() throws Exception {
  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(templates.generateWorkbook(DataImportTemplateService.TemplateVariant.EXAMPLE,new DataImportPolicy.Scope(false,false,org,branch),context)))) {
   var dni=wb.getSheet("MIEMBROS").getRow(1).getCell(6);assertEquals(CellType.STRING,dni.getCellType());assertEquals("00000001",dni.getStringCellValue());
  }
 }
 @Test void emptyTemplateDoesNotInsertSyntheticPeople() throws Exception {
  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(templates.generateWorkbook(DataImportTemplateService.TemplateVariant.EMPTY,new DataImportPolicy.Scope(false,true,org,null),context)))) {
   assertEquals(0,wb.getSheet("MIEMBROS").getLastRowNum());assertEquals(0,wb.getSheet("PERSONAL").getLastRowNum());
  }
 }
 @Test void globalTemplateSuppliesDocumentTypesAndRequiresNoSelectedCompany() throws Exception {
  try(var wb=WorkbookFactory.create(new ByteArrayInputStream(templates.generateWorkbook(DataImportTemplateService.TemplateVariant.EMPTY,new DataImportPolicy.Scope(true,true,null,null),context)))) {
   var catalog=wb.getSheet("00_CATALOGOS");
   assertNotNull(catalog);
   assertTrue(java.util.stream.StreamSupport.stream(catalog.spliterator(),false)
     .anyMatch(row->"DNI".equals(row.getCell(1).getStringCellValue())));
   assertEquals("empresa-a",wb.getSheet("00_CONTEXTO").getRow(1).getCell(0).getStringCellValue());
  }
 }
}
