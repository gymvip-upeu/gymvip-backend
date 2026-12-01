package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.service.AuditService;
import com.gymvip.service.DashboardService;
import com.gymvip.service.DataImportFailureAudit;
import com.gymvip.model.DataImportPolicy;
import com.gymvip.validator.DataImportRowValidation;
import com.gymvip.service.DataImportService;
import com.gymvip.service.DataImportTemplateService;
import com.gymvip.service.IncidentService;
import com.gymvip.service.ReportService;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DataImportRowValidationTest {
    Map<String,String> row(String sheet){var result=new HashMap<String,String>();for(var name:DataImportTemplateService.COLUMNS.get(sheet))result.put(name,"");result.put("empresa_codigo","empresa-a");result.put("sede_codigo","centro");return result;}
    void validate(String sheet,Map<String,String> row){DataImportRowValidation.validate(sheet,row,LocalDate.of(2026,11,30),LocalDateTime.of(2026,11,30,12,0),new ObjectMapper());}
    @Test void memberDniKeepsLeadingZerosAndRequiresAdult(){var d=row("MIEMBROS");d.putAll(Map.of("nombres","Ana","apellidos","Pérez","pais","PE","tipo_documento","DNI","numero_documento","00001234","fecha_nacimiento","1990-01-01"));assertDoesNotThrow(()->validate("MIEMBROS",d));assertEquals("00001234",d.get("numero_documento"));d.put("fecha_nacimiento","2015-01-01");assertThrows(IllegalArgumentException.class,()->validate("MIEMBROS",d));}
    @Test void planRetainsDecimalPriceAndRejectsFractionalDays(){var d=row("PLANES");d.putAll(Map.of("nombre","Mensual","precio_pen","120.50","duracion_dias","30"));assertDoesNotThrow(()->validate("PLANES",d));d.put("duracion_dias","30.5");assertThrows(IllegalArgumentException.class,()->validate("PLANES",d));d.put("duracion_dias","30");d.put("precio_pen","120.005");assertThrows(IllegalArgumentException.class,()->validate("PLANES",d));}
    @Test void classMustStartInTheFutureAndRespectCapacity(){var d=row("CLASES");d.putAll(Map.of("titulo","Yoga","categoria","Yoga","entrenador_correo","trainer@example.test","inicio","2027-01-01T18:00","duracion_minutos","60","capacidad","20"));assertDoesNotThrow(()->validate("CLASES",d));d.put("capacidad","0");assertThrows(IllegalArgumentException.class,()->validate("CLASES",d));}
    @Test void publicProfileRejectsUnsafeLinksAndOverlappingHours(){var d=row("PERFIL_COMERCIAL");d.putAll(Map.of("slug","empresa-a","titular","Empresa A","servicios_json","[]","fotos_json","[]","horarios_json","{\"monday\":\"06:00 - 12:00 | 14:00 - 22:00\"}"));assertDoesNotThrow(()->validate("PERFIL_COMERCIAL",d));d.put("sitio_web","javascript:alert(1)");assertThrows(IllegalArgumentException.class,()->validate("PERFIL_COMERCIAL",d));d.put("sitio_web","");d.put("horarios_json","{\"monday\":\"06:00 - 18:00 | 14:00 - 22:00\"}");assertThrows(IllegalArgumentException.class,()->validate("PERFIL_COMERCIAL",d));}
}
