package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.model.DataImportPolicy;
import com.gymvip.validator.DataImportRowValidation;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class DataImportWorkbookTest {
    private final DataImportTemplateService templates = new DataImportTemplateService();

    @Test void inventoryOpeningRequiresPositiveQuantityAndKeepsBarcodeAsText() {
        var cells = new LinkedHashMap<String,String>();
        cells.put("empresa_codigo","empresa-a");
        cells.put("sede_codigo","sede-a");
        cells.put("codigo_barras","0000123");
        cells.put("cantidad_inicial","12");
        DataImportRowValidation.validate("INVENTARIO",cells,LocalDate.now(),LocalDateTime.now(),new ObjectMapper());
        assertEquals("0000123",cells.get("codigo_barras"));
        for(String invalid:List.of("0","-1","0.5","100001","2147483648")) {
            cells.put("cantidad_inicial",invalid);
            assertThrows(IllegalArgumentException.class,()->DataImportRowValidation.validate(
                    "INVENTARIO",cells,LocalDate.now(),LocalDateTime.now(),new ObjectMapper()));
        }
    }

    @Test void barcodeStoredAsAnExcelNumberRequiresCorrectionInTheOriginalFile() throws Exception {
        try(var book=workbook()) {
            var sheet=book.getSheet("INVENTARIO");
            row(sheet,"empresa-a","sede-a","0000123","10");
            sheet.getRow(1).getCell(2).setCellValue(123d);
            var upload=DataImportServiceWorkbook.read(file("inventario.xlsx",bytes(book)));
            assertTrue(upload.rows().getFirst().errors().getFirst().startsWith("codigo_barras:"));
        }
    }

    @Test void specializedWorkbooksKeepOnlyTheRequestedDataAndTheDelegableRoles() throws Exception {
        var scope = new DataImportPolicy.Scope(false,false,java.util.UUID.randomUUID(),java.util.UUID.randomUUID());
        for(var dataset:List.of(DataImportPolicy.Dataset.PERSONAL,DataImportPolicy.Dataset.INVENTARIO)) {
            var bytes=templates.generateWorkbook(DataImportTemplateService.TemplateVariant.EXAMPLE,scope,List.of(),
                    List.of("ENTRENADOR","RECEPCION"),dataset,true);
            try(var book=WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
                assertEquals(4,book.getNumberOfSheets());
                assertNotNull(book.getSheet(dataset.name()));
                assertTrue(book.getSheet("00_INSTRUCCIONES").getRow(0).getCell(0).getStringCellValue().contains("v2"));
                if(dataset==DataImportPolicy.Dataset.PERSONAL) {
                    var roles=book.getSheet("00_CATALOGOS");
                    assertEquals("ENTRENADOR",roles.getRow(7).getCell(1).getStringCellValue());
                    assertEquals("RECEPCION",roles.getRow(8).getCell(1).getStringCellValue());
                    assertEquals(8,roles.getLastRowNum());
                }
            }
        }
    }

    @Test void rejectsFormulasEvenInReadOnlyMetadata() throws Exception {
        try (var book = new XSSFWorkbook()) {
            book.createSheet("00_CONTEXTO").createRow(0).createCell(0).setCellFormula("1+1");
            assertThrows(IllegalArgumentException.class, () -> DataImportServiceWorkbook.read(file("qa.xlsx", bytes(book))));
        }
    }

    @Test void rejectsAnUnknownSheetEvenWithMetadataPrefix() throws Exception {
        try (var book = new XSSFWorkbook()) {
            book.createSheet("00_PAGOS");
            var parsed = DataImportServiceWorkbook.read(file("qa.xlsx", bytes(book)));
            assertTrue(parsed.issues().stream().anyMatch(issue -> issue.contains("00_PAGOS")));
        }
    }

    @Test void rejectsMacroPartInAFileWithXlsxSuffix() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write(new byte[] {1});
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("xl/vbaProject.bin"));
            zip.write(new byte[] {1});
        }
        assertThrows(IllegalArgumentException.class, () -> DataImportServiceWorkbook.read(file("qa.xlsx", bytes.toByteArray())));
    }

    @Test void rejectsCorruptArchiveAndOversizedUploads() {
        assertThrows(IllegalArgumentException.class, () -> DataImportServiceWorkbook.read(file("qa.xlsx", new byte[] {1})));
        assertThrows(IllegalArgumentException.class,
                () -> DataImportServiceWorkbook.read(file("qa.xlsx", new byte[5 * 1024 * 1024 + 1])));
    }

    @Test void rejectsCompressedArchiveOverTheExpandedLimit() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));
            byte[] chunk = new byte[1024 * 1024];
            for (int i = 0; i < 49; i++) zip.write(chunk);
        }
        assertThrows(IllegalArgumentException.class, () -> DataImportServiceWorkbook.read(file("qa.xlsx", bytes.toByteArray())));
    }

    @Test void syntheticWorkbookUsesOriginalRecordCountsWithoutStoringAnUpload() throws Exception {
        try (var site = workbook(); var global = workbook()) {
            for (int n = 1; n <= 300; n++) {
                member(site.getSheet("MIEMBROS"), "vip-center-fit", "sede-central", n);
                member(global.getSheet("MIEMBROS"), "vip-center-fit", "sede-central", n);
            }
            int doc = 300;
            for (int company = 1; company <= 6; company++) {
                String code = "qa-empresa-" + company;
                row(global.getSheet("EMPRESAS"), code, "Empresa sintética " + company,
                        String.format(Locale.ROOT, "990000%05d", company), "qa-" + company + "@example.com");
                row(global.getSheet("PERFIL_COMERCIAL"), code, code, "Catálogo de prueba", "", "", "[]", "{}", "[]", "", "", "", "");
                for (int n = 1; n <= 5; n++) {
                    row(global.getSheet("PLANES"), code, "Plan QA " + n, "", "30", "150.00", "", "");
                }
                for (int branch = 1; branch <= 2; branch++) {
                    String branchCode = "qa-sede-" + branch;
                    row(global.getSheet("SEDES"), code, branchCode, "Sede QA " + branch, "Lima", "Centro", "Dirección sintética", "", "100");
                    for (int trainer = 1; trainer <= 4; trainer++) {
                        String email = code + "-" + branch + "-" + trainer + "@example.com";
                        row(global.getSheet("PERSONAL"), code, branchCode, email, "Ana", "Simulada", "ENTRENADOR", "");
                        row(global.getSheet("CLASES"), code, branchCode, "Funcional QA " + trainer, "FUNCIONAL", email,
                                LocalDate.now().plusYears(1) + "T18:00", "60", "20");
                    }
                    for (int n = 1; n <= 70; n++) member(global.getSheet("MIEMBROS"), code, branchCode, ++doc);
                }
            }
            var siteRows = DataImportServiceWorkbook.read(file("GENERADO_QA_SEDE_300.xlsx", bytes(site)));
            var globalRows = DataImportServiceWorkbook.read(file("GENERADO_QA_GLOBAL_1290.xlsx", bytes(global)));
            assertEquals(300, siteRows.rows().size());
            assertEquals(1290, globalRows.rows().size());
            assertTrue(siteRows.issues().isEmpty());
            assertTrue(globalRows.issues().isEmpty());
            var mapper = new ObjectMapper();
            var today = LocalDate.now();
            var now = LocalDateTime.now();
            for (var item : globalRows.rows()) {
                assertDoesNotThrow(() -> DataImportRowValidation.validate(
                        item.sheet(), new LinkedHashMap<>(item.data()), today, now, mapper), item.key());
            }
            var numericCodes = globalRows.rows().stream().filter(x -> x.sheet().equals("MIEMBROS"))
                    .limit(300).map(x -> x.data().get("numero_documento")).toList();
            assertEquals("00000001", numericCodes.getFirst());
            assertEquals(siteRows.rows().stream().map(x -> x.data().get("numero_documento")).toList(), numericCodes);
        }
    }

    private XSSFWorkbook workbook() throws Exception {
        return (XSSFWorkbook) WorkbookFactory.create(new ByteArrayInputStream(templates.generateWorkbook(
                DataImportTemplateService.TemplateVariant.EMPTY, new DataImportPolicy.Scope(true, true, null, null), List.of())));
    }

    private static void member(org.apache.poi.ss.usermodel.Sheet sheet, String company, String branch, int number) {
        row(sheet, company, branch, "Nombre", "Sintético", "PE", "DNI", String.format(Locale.ROOT, "%08d", number),
                "1990-01-01", "", "qa-member-" + number + "@example.com");
    }

    private static void row(org.apache.poi.ss.usermodel.Sheet sheet, String... cells) {
        var row = sheet.createRow(sheet.getLastRowNum() + 1);
        for (int index = 0; index < cells.length; index++) row.createCell(index).setCellValue(cells[index]);
    }

    private static byte[] bytes(org.apache.poi.ss.usermodel.Workbook book) throws java.io.IOException {
        var bytes = new ByteArrayOutputStream();
        book.write(bytes);
        return bytes.toByteArray();
    }

    private static MockMultipartFile file(String name, byte[] bytes) {
        return new MockMultipartFile("file", name, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes);
    }
}
