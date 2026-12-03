package com.gymvip.service;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipInputStream;

final class DataImportServiceWorkbook {
    private static final long MAX_BYTES = 5L * 1024 * 1024;
    private static final long MAX_EXPANDED_BYTES = 48L * 1024 * 1024;
    private static final int MAX_ROWS = 2000;
    private static final Set<String> METADATA = Set.of("00_INSTRUCCIONES", "00_CONTEXTO", "00_CATALOGOS");

    record InputRow(String sheet, int number, Map<String, String> data, List<String> errors) {
        String key() { return sheet + ":" + number; }
        String company() { return data.get("empresa_codigo"); }
    }

    record Upload(String filename, byte[] bytes, List<InputRow> rows, List<String> issues) {}

    private DataImportServiceWorkbook() {}

    /** Writes data cells as strings, never formulas; keeps source row coordinates for review. */
    static byte[] corrected(List<InputRow> rows,Set<String> exclusions) {
        try(var workbook=new XSSFWorkbook();var out=new ByteArrayOutputStream()) {
            var text=workbook.createCellStyle();text.setDataFormat(workbook.createDataFormat().getFormat("@"));
            var help=workbook.createSheet("00_INSTRUCCIONES");
            help.createRow(0).createCell(0).setCellValue("Archivo corregido; no acredita aprobación ni activación. Para reanudar un lote previo usa el archivo original y las decisiones del historial.");
            var includedSheets=new HashSet<String>();
            for(var row:rows) includedSheets.add(row.sheet());
            for(var definition:DataImportTemplateService.COLUMNS.entrySet()) {
                if (!includedSheets.contains(definition.getKey())) continue;
                var sheet=workbook.createSheet(definition.getKey());
                var header=sheet.createRow(0);
                for(int i=0;i<definition.getValue().size();i++) { header.createCell(i).setCellValue(definition.getValue().get(i));sheet.setDefaultColumnStyle(i,text); }
            }
            for(var input:rows) {
                if(exclusions.contains(input.key()))continue;
                var row=workbook.getSheet(input.sheet()).createRow(input.number()-1);
                var columns=DataImportTemplateService.COLUMNS.get(input.sheet());
                for(int i=0;i<columns.size();i++){var cell=row.createCell(i,CellType.STRING);cell.setCellValue(input.data().getOrDefault(columns.get(i),""));cell.setCellStyle(text);}
            }
            workbook.write(out);
            byte[] bytes=out.toByteArray();
            if(bytes.length>MAX_BYTES)throw new IllegalArgumentException("El archivo corregido supera 5 MB.");
            checkZip(bytes);
            return bytes;
        } catch(IOException failure) { throw new IllegalArgumentException("No se pudo generar el XLSX corregido."); }
    }

    static Upload read(MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > MAX_BYTES || file.getOriginalFilename() == null
                || !file.getOriginalFilename().toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
            throw new IllegalArgumentException("Selecciona un archivo .xlsx de hasta 5 MB.");
        }
        try {
            byte[] bytes = file.getBytes();
            if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("El archivo supera 5 MB.");
            checkZip(bytes);
            try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
                if (workbook.isMacroEnabled()) throw new IllegalArgumentException("No se admiten archivos con macros.");
                if (workbook.getNumberOfSheets() > 12) throw new IllegalArgumentException("La plantilla admite como máximo 12 hojas.");
                return readSheets(filename(file), bytes, workbook);
            }
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalArgumentException("No se pudo analizar el XLSX. Revisa el formato y usa una plantilla vigente.");
        }
    }

    private static void checkZip(byte[] bytes) throws IOException {
        var names = new HashSet<String>();
        long expanded = 0;
        byte[] buffer = new byte[8192];
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName().toLowerCase(Locale.ROOT);
                if (!names.add(name) || names.size() > 256 || name.startsWith("/") || name.contains("\\")
                        || List.of(name.split("/")).contains("..")) {
                    throw new IllegalArgumentException("El paquete XLSX contiene entradas inválidas.");
                }
                if (name.contains("vbaproject") || name.startsWith("xl/macrosheets/") || name.startsWith("xl/activex/")
                        || name.startsWith("xl/embeddings/") || name.startsWith("xl/externallinks/")) {
                    throw new IllegalArgumentException("No se admiten macros, objetos incrustados ni libros vinculados.");
                }
                for (int length = zip.read(buffer); length != -1; length = zip.read(buffer)) {
                    expanded += length;
                    if (expanded > MAX_EXPANDED_BYTES) throw new IllegalArgumentException("El XLSX excede el tamaño descomprimido permitido.");
                }
            }
        }
        if (!names.contains("[content_types].xml")) throw new IllegalArgumentException("El archivo no es un paquete XLSX válido.");
    }

    private static Upload readSheets(String filename, byte[] bytes, XSSFWorkbook workbook) {
        var issues = new ArrayList<String>();
        var rows = new ArrayList<InputRow>();
        var formatter = new DataFormatter(Locale.ROOT);
        for (var sheet : workbook) {
            String name = sheet.getSheetName();
            if (!METADATA.contains(name) && !DataImportTemplateService.COLUMNS.containsKey(name)) {
                issues.add("Hoja no compatible: " + name + ". Usa una plantilla vigente.");
            }
            for (var row : sheet) {
                for (var cell : row) {
                    if (cell.getCellType() == CellType.FORMULA || cell.getCellType() == CellType.ERROR) {
                        throw new IllegalArgumentException("No se admiten fórmulas ni celdas con error en el XLSX.");
                    }
                }
            }
        }
        for (var definition : DataImportTemplateService.COLUMNS.entrySet()) {
            String name = definition.getKey();
            var sheet = workbook.getSheet(name);
            if (sheet == null) continue;
            if (sheet.getLastRowNum() > MAX_ROWS) throw new IllegalArgumentException("El archivo supera 2000 filas por hoja.");
            var columns = definition.getValue();
            if (!validHeader(sheet.getRow(0), columns, formatter)) {
                issues.add("Encabezados inválidos en " + name + ". Usa las columnas de la plantilla vigente.");
                continue;
            }
            for (int index = 1; index <= sheet.getLastRowNum(); index++) {
                var row = sheet.getRow(index);
                if (row == null || empty(row, formatter)) continue;
                if (rows.size() == MAX_ROWS) throw new IllegalArgumentException("El lote supera 2000 filas.");
                if (row.getLastCellNum() > columns.size()) {
                    issues.add("La hoja " + name + " contiene columnas adicionales en la fila " + (index + 1) + ".");
                }
                var data = new LinkedHashMap<String, String>();
                var errors = new ArrayList<String>();
                for (int column = 0; column < columns.size(); column++) {
                    Cell cell = row.getCell(column);
                    if (name.equals("INVENTARIO") && columns.get(column).equals("codigo_barras")
                            && cell!=null && cell.getCellType()==CellType.NUMERIC) {
                        errors.add("codigo_barras: escribe el código como texto para conservar todos sus dígitos.");
                    }
                    String value = text(cell, formatter);
                    if (value.length() > 15000) errors.add("Una celda supera el tamaño permitido.");
                    data.put(columns.get(column), value);
                }
                rows.add(new InputRow(name, index + 1, data, errors));
            }
        }
        if (rows.isEmpty()) issues.add("El archivo no contiene filas de datos.");
        return new Upload(filename, bytes, List.copyOf(rows), List.copyOf(issues));
    }

    private static boolean validHeader(Row header, List<String> columns, DataFormatter formatter) {
        if (header == null || header.getLastCellNum() != columns.size()) return false;
        for (int column = 0; column < columns.size(); column++) {
            if (!columns.get(column).equals(text(header.getCell(column), formatter))) return false;
        }
        return true;
    }

    private static boolean empty(Row row, DataFormatter formatter) {
        for (var cell : row) if (!text(cell, formatter).isBlank()) return false;
        return true;
    }

    private static String text(Cell cell, DataFormatter formatter) {
        if (cell == null) return "";
        if (cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
            var date = cell.getLocalDateTimeCellValue();
            return date.toLocalTime().equals(LocalTime.MIDNIGHT) ? date.toLocalDate().toString() : date.toString();
        }
        return formatter.formatCellValue(cell).trim();
    }

    static String filename(MultipartFile file) {
        String name = file == null ? "archivo.xlsx" : Objects.toString(file.getOriginalFilename(), "archivo.xlsx");
        name = name.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "");
        return name.substring(0, Math.min(name.length(), 180));
    }
}
