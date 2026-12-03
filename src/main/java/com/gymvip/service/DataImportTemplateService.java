package com.gymvip.service;

import com.gymvip.model.DataImportPolicy;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import java.io.*;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

@Service
public class DataImportTemplateService {
    public enum TemplateVariant { EMPTY, DEMO, EXAMPLE }
    public static final Map<String,List<String>> COLUMNS;
    static {
        var columns=new LinkedHashMap<String,List<String>>();
        columns.put("EMPRESAS",List.of("empresa_codigo","nombre","ruc","correo_contacto"));
        columns.put("SEDES",List.of("empresa_codigo","sede_codigo","nombre","ciudad","distrito","direccion","telefono","capacidad"));
        columns.put("PERSONAL",List.of("empresa_codigo","sede_codigo","correo","nombres","apellidos","rol","telefono"));
        columns.put("MIEMBROS",List.of("empresa_codigo","sede_codigo","nombres","apellidos","pais","tipo_documento","numero_documento","fecha_nacimiento","telefono","correo"));
        columns.put("PLANES",List.of("empresa_codigo","nombre","descripcion","duracion_dias","precio_pen","beneficios","condiciones"));
        columns.put("CLASES",List.of("empresa_codigo","sede_codigo","titulo","categoria","entrenador_correo","inicio","duracion_minutos","capacidad"));
        columns.put("PERFIL_COMERCIAL",List.of("empresa_codigo","slug","titular","frase","descripcion","servicios_json","horarios_json","fotos_json","referencia_ubicacion","whatsapp","instagram","sitio_web"));
        columns.put("INVENTARIO",List.of("empresa_codigo","sede_codigo","codigo_barras","cantidad_inicial"));
        COLUMNS=Collections.unmodifiableMap(columns);
    }
    public byte[] generateWorkbook(TemplateVariant variant,DataImportPolicy.Scope scope,List<Map<String,Object>> context) {
        return generateWorkbook(variant,scope,context,List.of());
    }
    public byte[] generateWorkbook(TemplateVariant variant,DataImportPolicy.Scope scope,List<Map<String,Object>> context,List<String> roles) {
        return generateWorkbook(variant,scope,context,roles,DataImportPolicy.Dataset.COMPLETO,true);
    }
    public byte[] generateWorkbook(TemplateVariant variant,DataImportPolicy.Scope scope,List<Map<String,Object>> context,
                                   List<String> roles, DataImportPolicy.Dataset dataset, boolean inventoryAllowed) {
        try(var workbook=new XSSFWorkbook();var out=new ByteArrayOutputStream()) {
            var header=workbook.createCellStyle();var font=workbook.createFont();font.setBold(true);font.setColor(IndexedColors.WHITE.getIndex());header.setFont(font);header.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            var text=workbook.createCellStyle();text.setDataFormat(workbook.createDataFormat().getFormat("@"));
            var instructions=workbook.createSheet("00_INSTRUCCIONES");
            String[] help={"GYM VIP - Plantilla v2 | Alcance "+scope.kind()+" | "+dataset, "Solo creacion: los registros existentes se conservan. Validar y confirmar son pasos separados.",
                "Usa los códigos de 00_CONTEXTO. El servidor determina qué empresas y sedes están autorizadas.",
                "GLOBAL: declara nuevos códigos de empresa en EMPRESAS y úsalos en sus registros dependientes.",
                "Las empresas nuevas y sus dependientes esperan la aprobación por afiliación. Guarda el archivo para continuar.",
                "PERSONAL: elige un rol de 00_CATALOGOS. La activación se gestiona de forma individual.",
                "MIEMBROS: mayores de 18; documento en TEXTO. Se registra ficha presencial sin inventar consentimiento ni habilitar cuenta de app.",
                "MIEMBROS pais: código ISO 3166-1 alpha-2 reconocido; ejemplo PE. Perú/Peru se normalizan a PE. Vacío conserva PE; un país desconocido se rechaza.",
                "Documentos admitidos: DNI, CE o CARNET_EXTRANJERIA y PASAPORTE. Mantén el documento como TEXTO para conservar ceros iniciales; DNI peruano: 8 dígitos.",
                "Obligatorios: empresa_codigo y datos identificadores de la entidad; sede_codigo en SEDES, PERSONAL, MIEMBROS y CLASES. MIEMBROS: nombres, apellidos, tipo_documento, numero_documento y fecha_nacimiento.",
                "Opcionales MIEMBROS: teléfono y correo; pais vacío aplica PE. PLANES: descripción, beneficios y condiciones opcionales. PERSONAL: teléfono opcional; correo y rol delegable obligatorios.",
                "INVENTARIO: usa el código de barras del suplemento de esa sede como texto y entre 1 y 100000 unidades. Los productos con stock o movimientos se omiten.",
                "CLASES: requieren entrenador ACTIVO de esa sede. Si está pendiente, revalida después de activarlo.",
                "PLANES y PERFIL_COMERCIAL son de empresa; un responsable de sede no puede modificarlos.",
                "PERFIL_COMERCIAL se crea BORRADOR. servicios_json: [{\"title\":\"Yoga\",\"description\":\"Clase guiada\",\"imageUrl\":\"\",\"videoUrl\":\"\"}]. fotos_json: [\"https://...\"].",
                "horarios_json: {\"monday\":\"06:00 - 12:00 | 14:00 - 22:00\",\"sunday\":\"Cerrado\"}. Fecha YYYY-MM-DD; inicio clase YYYY-MM-DDTHH:mm (Lima).",
                "Solo .xlsx, maximo 5 MB / 48 MB descomprimidos / 2000 filas por lote. No formulas, macros ni columnas desconocidas. Corrige campos permitidos o excluye filas y vuelve a validar.",
                "La confirmacion vuelve a validar. El historial identifica las unidades de empresa creadas, omitidas, pendientes o rechazadas.",
                "Para continuar, vuelve a cargar el archivo original con las correcciones y exclusiones registradas en el historial. El XLSX corregido inicia una revisión nueva y no reemplaza el original para reanudar.",
                "DEMO y EXAMPLE son ejemplos sinteticos para adaptar; no representan empresas, personas ni aprobaciones reales."};
            for(int i=0;i<help.length;i++) instructions.createRow(i).createCell(0).setCellValue(help[i]);instructions.setColumnWidth(0,24000);
            var ctx=workbook.createSheet("00_CONTEXTO");write(ctx,0,List.of("empresa_codigo","empresa","sede_codigo","sede"),header);
            int position=1;for(var item:context) write(ctx,position++,List.of(Objects.toString(item.get("empresa_codigo"),""),Objects.toString(item.get("empresa"),""),Objects.toString(item.get("sede_codigo"),""),Objects.toString(item.get("sede"),"")),null);
            var codes=workbook.createSheet("00_CATALOGOS");
            write(codes,0,List.of("tipo","codigo","detalle"),header);
            write(codes,1,List.of("DOCUMENTO","DNI","PE: 8 dígitos, usa texto para conservar ceros"),null);
            write(codes,2,List.of("DOCUMENTO","CARNET_EXTRANJERIA","También se acepta el alias CE"),null);
            write(codes,3,List.of("DOCUMENTO","PASAPORTE","Usa texto"),null);
            write(codes,4,List.of("FORMATO","YYYY-MM-DD","Fecha de nacimiento"),null);
            write(codes,5,List.of("FORMATO","YYYY-MM-DDTHH:mm","Inicio de clase en Lima"),null);
            write(codes,6,List.of("EJEMPLO","00000001","Documento sintético de ejemplo"),null);
            int roleRow=7;
            for(String role:roles) write(codes,roleRow++,List.of("ROL",role,"Delegable por la cuenta que descargó esta plantilla"),null);
            boolean global=scope.kind()==DataImportPolicy.Kind.GLOBAL_MULTIEMPRESA;
            String company=global||context.isEmpty()?"empresa-sintetica":Objects.toString(context.getFirst().get("empresa_codigo"),"");
            String authorizedBranch=global||context.isEmpty()?"":Objects.toString(context.getFirst().get("sede_codigo"),"");
            String branch=authorizedBranch.isBlank()?"sede-sintetica":authorizedBranch;
            String trainer=global?"entrenador@example.invalid":"entrenador-activo@example.invalid";
            String exampleStart=LocalDate.now(ZoneId.of("America/Lima")).plusMonths(1)+"T18:00";
            for(var definition:COLUMNS.entrySet()) {
                String name=definition.getKey();
                if(dataset!=DataImportPolicy.Dataset.COMPLETO && !name.equals(dataset.name()))continue;
                if(name.equals("INVENTARIO") && !inventoryAllowed)continue;
                if(name.equals("EMPRESAS")&&scope.kind()!=DataImportPolicy.Kind.GLOBAL_MULTIEMPRESA)continue;
                if(Set.of("SEDES","PLANES","PERFIL_COMERCIAL").contains(name)&&!scope.companyWide())continue;
                var sheet=workbook.createSheet(name);write(sheet,0,definition.getValue(),header);sheet.createFreezePane(0,1);
                for(int column=0;column<definition.getValue().size();column++){sheet.setColumnWidth(column,6200);sheet.setDefaultColumnStyle(column,text);}
                if(name.equals("MIEMBROS")) {
                    dropdown(sheet,definition.getValue().indexOf("tipo_documento"),List.of("DNI","CE","CARNET_EXTRANJERIA","PASAPORTE"));
                    // All ISO codes remain valid; the compact dropdown suggests common options without rejecting other recognized countries.
                    dropdown(sheet,definition.getValue().indexOf("pais"),List.of("PE","AR","BO","BR","CL","CO","EC","ES","MX","US","UY","VE"));
                }
                if(name.equals("PERSONAL")&&!roles.isEmpty())dropdown(sheet,definition.getValue().indexOf("rol"),roles);
                if(variant!=TemplateVariant.EMPTY && (!name.equals("INVENTARIO") || dataset==DataImportPolicy.Dataset.INVENTARIO)) {
                    List<String> example=switch(name) {
                        case "EMPRESAS"->List.of(company,"Ejemplo sintético de empresa","99000000001","contacto@example.invalid");
                        case "SEDES"->List.of(company,authorizedBranch.isBlank()?branch:"nueva-sede","Nueva sede","Lima","Centro","Completar direccion real","", "80");
                        case "INVENTARIO"->List.of(company,branch,"0000000000001","10");
                        case "PERSONAL"->List.of(company,branch,"entrenador@example.invalid","Nombre","Apellido","ENTRENADOR","");
                        case "MIEMBROS"->List.of(company,branch,"Nombre","Apellido","PE","DNI","00000001","1990-01-01","","");
                        case "PLANES"->List.of(company,"Plan de ejemplo","Adaptar antes de importar","30","100.00","","Revisar condiciones");
                        case "CLASES"->List.of(company,branch,"Clase de ejemplo","FUNCIONAL",trainer,exampleStart,"60","20");
                        default->List.of(company,"gym-ejemplo","Nombre del gimnasio","Propuesta de valor","Descripcion para revisar","[]","{}","[]","Referencia real de ubicacion","","","");
                    };write(sheet,1,example,text);
                }
            }
            workbook.write(out);return out.toByteArray();
        }catch(IOException error){throw new IllegalStateException("No se pudo generar la plantilla.",error);}
    }
    private void write(Sheet sheet,int index,List<String> values,CellStyle style){var row=sheet.createRow(index);for(int i=0;i<values.size();i++){var cell=row.createCell(i);cell.setCellValue(values.get(i));if(style!=null)cell.setCellStyle(style);}}
    private void dropdown(Sheet sheet,int column,List<String> values) {
        var helper=sheet.getDataValidationHelper();
        var constraint=helper.createExplicitListConstraint(values.toArray(String[]::new));
        var validation=helper.createValidation(constraint,new org.apache.poi.ss.util.CellRangeAddressList(1,2000,column,column));
        validation.setEmptyCellAllowed(true);validation.setShowErrorBox(false);validation.setSuppressDropDownArrow(true);
        sheet.addValidationData(validation);
    }
}
