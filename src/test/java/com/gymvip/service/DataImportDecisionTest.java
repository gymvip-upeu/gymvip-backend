package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DataImportDecisionTest {
    private final ObjectMapper mapper = new ObjectMapper();
    @Test void correctionAndExclusionPreserveValuesAndCanonicalOrder() {
        var choices = DataImportDecisions.parse("[{\"sheetName\":\"MIEMBROS\",\"rowNumber\":2,\"action\":\"EXCLUDE\",\"fieldOverrides\":{\"pais\":\" PE \"}}]", mapper);
        var row = new DataImportServiceWorkbook.InputRow("MIEMBROS",2,DataImportCountryTest.member("Perú"),List.of());
        var applied = DataImportDecisions.apply(List.of(row),choices);
        assertEquals("PE",applied.getFirst().data().get("pais"));
        assertEquals("Perú",row.data().get("pais"));
        assertEquals("PE",choices.getFirst().fieldOverrides().get("pais"));
        assertTrue(DataImportDecisions.hasCorrections(choices));
    }
    @Test void forbidsScopePrivilegeAndUniqueIdentityCorrections() {
        for(String field:List.of("empresa_codigo","sede_codigo","rol","ruc","correo","numero_documento","tipo_documento","organizationId")) {
            String json="[{\"sheetName\":\"MIEMBROS\",\"rowNumber\":2,\"action\":\"CORRECT\",\"fieldOverrides\":{\""+field+"\":\"x\"}}]";
            assertThrows(IllegalArgumentException.class,()->DataImportDecisions.parse(json,mapper),field);
        }
    }
    @Test void rejectsDuplicateDecisionsAndReferencesOutsideWorkbook() {
        String choice="{\"sheetName\":\"MIEMBROS\",\"rowNumber\":2,\"action\":\"EXCLUDE\"}";
        assertThrows(IllegalArgumentException.class,()->DataImportDecisions.parse("["+choice+","+choice+"]",mapper));
        assertThrows(IllegalArgumentException.class,()->DataImportDecisions.apply(List.of(),DataImportDecisions.parse("["+choice+"]",mapper)));
        assertFalse(DataImportDecisions.hasCorrections(DataImportDecisions.parse("["+choice+"]",mapper)));
    }
    @Test void correctedLongCellIsRevalidatedWithoutDroppingStructuralErrors() {
        String lengthError="Una celda supera el tamaño permitido.";
        var data=DataImportCountryTest.member("PE");data.put("nombres","x".repeat(15001));
        var row=new DataImportServiceWorkbook.InputRow("MIEMBROS",2,data,List.of(lengthError));
        var choices=DataImportDecisions.parse("[{\"sheetName\":\"MIEMBROS\",\"rowNumber\":2,\"action\":\"CORRECT\",\"fieldOverrides\":{\"nombres\":\"Ana\"}}]",mapper);
        var corrected=DataImportDecisions.apply(List.of(row),choices).getFirst();
        assertEquals("Ana",corrected.data().get("nombres"));
        assertTrue(corrected.errors().isEmpty());
        assertEquals(List.of(lengthError),row.errors());
        assertEquals(15001,row.data().get("nombres").length());

        var structural=new DataImportServiceWorkbook.InputRow("MIEMBROS",2,data,List.of("Error estructural de origen.",lengthError));
        assertEquals(List.of("Error estructural de origen."),DataImportDecisions.apply(List.of(structural),choices).getFirst().errors());
        var stillInvalid=new LinkedHashMap<>(data);stillInvalid.put("apellidos","y".repeat(15001));
        var remaining=new DataImportServiceWorkbook.InputRow("MIEMBROS",2,stillInvalid,List.of(lengthError,lengthError));
        assertEquals(List.of(lengthError),DataImportDecisions.apply(List.of(remaining),choices).getFirst().errors());
        assertEquals(row.errors(),DataImportDecisions.apply(List.of(row),List.of()).getFirst().errors());
    }
    @Test void correctedWorkbookRoundTripsTextAndOmitsOnlyExcludedRows() throws Exception {
        var data=DataImportCountryTest.member("PE");data.put("nombres","=1+1");
        var row=new DataImportServiceWorkbook.InputRow("MIEMBROS",2,data,List.of());
        byte[] bytes=DataImportServiceWorkbook.corrected(List.of(row),Set.of());
        var parsed=DataImportServiceWorkbook.read(new org.springframework.mock.web.MockMultipartFile("file","corrected.xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",bytes));
        assertEquals("=1+1",parsed.rows().getFirst().data().get("nombres"));
        assertEquals("00001234",parsed.rows().getFirst().data().get("numero_documento"));
    }
}
