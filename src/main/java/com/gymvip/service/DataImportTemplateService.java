package com.gymvip.service;

import com.gymvip.model.DataImportPolicy;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import java.io.*;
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
        COLUMNS=Collections.unmodifiableMap(columns);
    }
    public byte[] generateWorkbook(TemplateVariant variant,DataImportPolicy.Scope scope,List<Map<String,Object>> context) {
        try(var workbook=new XSSFWorkbook();var out=new ByteArrayOutputStream()) {
            var header=workbook.createCellStyle();var font=workbook.createFont();font.setBold(true);font.setColor(IndexedColors.WHITE.getIndex());header.setFont(font);header.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            var text=workbook.createCellStyle();text.setDataFormat(workbook.createDataFormat().getFormat("@"));
            var instructions=workbook.createSheet("00_INSTRUCCIONES");
            String[] help={"GYM VIP - Importacion jerarquica XLSX", "Solo creacion: no reemplaza registros existentes. Validar y confirmar son pasos separados.",
                "Todas las filas deben usar empresa_codigo y, cuando corresponda, sede_codigo del contexto autorizado.",
                "EMPRESAS nuevas: quedan PENDIENTE_APROBACION. No se activan ni se inventa aceptacion legal. Tramite de afiliacion independiente.",
                "No importe hijos de una empresa pendiente. Termine primero su aprobacion y descargue el contexto actualizado.",
                "PERSONAL: roles delegables, sin administradores de empresa/plataforma. Invitacion de activacion, nunca contrasenas en el Excel.",
                "MIEMBROS: mayores de 18; documento en TEXTO. Se registra ficha presencial sin inventar consentimiento ni habilitar cuenta de app.",
                "CLASES: requieren entrenador ACTIVO de esa sede. Importe personal, active invitaciones y despues importe clases.",
                "PLANES y PERFIL_COMERCIAL son de empresa; un responsable de sede no puede modificarlos.",
                "PERFIL_COMERCIAL se crea BORRADOR. servicios_json: [{\"title\":\"Yoga\",\"description\":\"Clase guiada\",\"imageUrl\":\"\",\"videoUrl\":\"\"}]. fotos_json: [\"https://...\"].",
                "horarios_json: {\"monday\":\"06:00 - 12:00 | 14:00 - 22:00\",\"sunday\":\"Cerrado\"}. Fecha YYYY-MM-DD; inicio clase YYYY-MM-DDTHH:mm (Lima).",
                "Solo .xlsx, maximo 5 MB / 2000 filas. No formulas, macros ni columnas desconocidas. Corrija errores o excluya filas y vuelva a validar.",
                "La confirmacion revalida archivo, ambito y dependencias. Se aplica todo el lote o nada. Las filas existentes se omiten.",
                "DEMO y EXAMPLE son ejemplos sinteticos para adaptar; no representan empresas, personas ni aprobaciones reales."};
            for(int i=0;i<help.length;i++) instructions.createRow(i).createCell(0).setCellValue(help[i]);instructions.setColumnWidth(0,24000);
            var ctx=workbook.createSheet("00_CONTEXTO");write(ctx,0,List.of("empresa_codigo","empresa","sede_codigo","sede"),header);
            int position=1;for(var item:context) write(ctx,position++,List.of(Objects.toString(item.get("empresa_codigo"),""),Objects.toString(item.get("empresa"),""),Objects.toString(item.get("sede_codigo"),""),Objects.toString(item.get("sede"),"")),null);
            String company=context.isEmpty()?"empresa_aprobada":Objects.toString(context.getFirst().get("empresa_codigo"),"");
            String branch=context.isEmpty()?"sede_existente":Objects.toString(context.getFirst().get("sede_codigo"),"");
            for(var definition:COLUMNS.entrySet()) {
                String name=definition.getKey();if(name.equals("EMPRESAS")&&!scope.platform())continue;
                if(Set.of("SEDES","PLANES","PERFIL_COMERCIAL").contains(name)&&!scope.companyWide())continue;
                var sheet=workbook.createSheet(name);write(sheet,0,definition.getValue(),header);sheet.createFreezePane(0,1);
                for(int column=0;column<definition.getValue().size();column++){sheet.setColumnWidth(column,6200);sheet.setDefaultColumnStyle(column,text);}
                if(variant!=TemplateVariant.EMPTY) {
                    List<String> example=switch(name) {
                        case "EMPRESAS"->List.of(company,"Empresa existente o solicitud por revisar","20123456789","contacto@example.invalid");
                        case "SEDES"->List.of(company,"nueva-sede","Nueva sede","Lima","Centro","Completar direccion real","", "80");
                        case "PERSONAL"->List.of(company,branch,"entrenador@example.invalid","Nombre","Apellido","ENTRENADOR","");
                        case "MIEMBROS"->List.of(company,branch,"Nombre","Apellido","PE","DNI","00000001","1990-01-01","","");
                        case "PLANES"->List.of(company,"Plan de ejemplo","Adaptar antes de importar","30","100.00","","Revisar condiciones");
                        case "CLASES"->List.of(company,branch,"Clase de ejemplo","FUNCIONAL","entrenador-activo@example.invalid","2027-01-15T18:00","60","20");
                        default->List.of(company,"gym-ejemplo","Nombre del gimnasio","Propuesta de valor","Descripcion para revisar","[]","{}","[]","Referencia real de ubicacion","","","");
                    };write(sheet,1,example,text);
                }
            }
            workbook.write(out);return out.toByteArray();
        }catch(IOException error){throw new IllegalStateException("No se pudo generar la plantilla.",error);}
    }
    private void write(Sheet sheet,int index,List<String> values,CellStyle style){var row=sheet.createRow(index);for(int i=0;i<values.size();i++){var cell=row.createCell(i);cell.setCellValue(values.get(i));if(style!=null)cell.setCellStyle(style);}}
}
