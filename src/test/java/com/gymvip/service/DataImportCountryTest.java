package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.validator.DataImportRowValidation;
import org.junit.jupiter.api.*;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;

class DataImportCountryTest {
    static Map<String,String> member(String country){
        var row=new LinkedHashMap<String,String>();
        for(String column:DataImportTemplateService.COLUMNS.get("MIEMBROS"))row.put(column,"");
        row.putAll(Map.of("empresa_codigo","vip-center-fit","sede_codigo","sede-central","nombres","Persona",
                "apellidos","Sintética","pais",country,"tipo_documento","DNI","numero_documento","00001234","fecha_nacimiento","1990-01-01"));
        return row;
    }
    static void validate(Map<String,String> row){DataImportRowValidation.validate("MIEMBROS",row,
            LocalDate.of(2026,12,1),LocalDateTime.of(2026,12,1,12,0),new ObjectMapper());}
    @TestFactory Stream<DynamicTest> normalizesKnownCountriesBeforeIdentity(){
        return Stream.of(new String[]{"PE","PE"},new String[]{"pe","PE"},new String[]{"Perú","PE"},
                new String[]{"Peru","PE"},new String[]{"PERÚ","PE"},new String[]{"  Perú  ","PE"},
                new String[]{"","PE"},new String[]{"US","US"},new String[]{"España","ES"},new String[]{"United States","US"})
                .map(pair->DynamicTest.dynamicTest("country "+pair[0],()->{
                    var row=member(pair[0]);validate(row);assertEquals(pair[1],row.get("pais"));assertEquals("00001234",row.get("numero_documento"));
                }));
    }
    @TestFactory Stream<DynamicTest> rejectsUnknownCountries(){
        return Stream.of("ZZ","XX","Atlantis").map(value->DynamicTest.dynamicTest(value,()->assertThrows(IllegalArgumentException.class,()->validate(member(value)))));
    }
    @Test void documentTypesAndOptionalFieldsRemainCompatible(){
        for(String type:List.of("CE","CARNET_EXTRANJERIA","PASAPORTE")){
            var row=member("Peru");row.put("tipo_documento",type);row.put("numero_documento","00AB12345");
            validate(row);assertEquals("00AB12345",row.get("numero_documento"));
            assertEquals(type.equals("CE")?"CARNET_EXTRANJERIA":type,row.get("tipo_documento"));
            assertEquals("",row.get("correo"));assertEquals("",row.get("telefono"));
        }
        var foreign=member("US");foreign.put("numero_documento","A123");assertDoesNotThrow(()->validate(foreign));
    }
    @Test void doesNotWeakenDniDateOrAdultPolicy(){
        var badDni=member("Peru");badDni.put("numero_documento","1234567");assertThrows(IllegalArgumentException.class,()->validate(badDni));
        var date=member("PE");date.put("fecha_nacimiento","2020-02-31");assertThrows(IllegalArgumentException.class,()->validate(date));
        var child=member("PE");child.put("fecha_nacimiento","2015-01-01");assertThrows(IllegalArgumentException.class,()->validate(child));
    }
}
