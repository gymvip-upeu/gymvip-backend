package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.entity.Account;
import com.gymvip.model.DataImportPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DataImportV5ValidationTest {
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final DataImportServiceValidation validation=new DataImportServiceValidation(jdbc,new ObjectMapper(),Clock.fixed(Instant.parse("2026-12-01T17:00:00Z"),ZoneOffset.UTC));
    private final DataImportPolicy.Scope scope=new DataImportPolicy.Scope(true,true,null,null);
    @Test void normalizedCountryParticipatesInDuplicateIdentityBeforeAnyQuery() {
        var rows=List.of(new DataImportServiceWorkbook.InputRow("MIEMBROS",2,DataImportCountryTest.member("Perú"),List.of()),
                new DataImportServiceWorkbook.InputRow("MIEMBROS",3,DataImportCountryTest.member("PE"),List.of()));
        var plans=validation.prepareRows(rows,Set.of(),Map.of(),scope,new Account()).get("vip-center-fit");
        assertTrue(plans.stream().allMatch(row->row.state()==DataImportServiceValidation.State.DUPLICATE));
        assertTrue(plans.stream().allMatch(row->row.data().get("pais").equals("PE")));
        verifyNoInteractions(jdbc);
    }
    @Test void maximumBatchNormalizesAndRetainsEveryRow() {
        var rows=new ArrayList<DataImportServiceWorkbook.InputRow>();
        for(int i=0;i<2000;i++) {
            var data=DataImportCountryTest.member(i%2==0?"Perú":"PE");data.put("numero_documento",String.format("%08d",i+1));
            rows.add(new DataImportServiceWorkbook.InputRow("MIEMBROS",i+2,data,List.of()));
        }
        long start=System.nanoTime();
        var plans=validation.prepareRows(rows,Set.of(),Map.of(),scope,new Account()).get("vip-center-fit");
        assertEquals(2000,plans.size());assertTrue(plans.stream().allMatch(row->row.state()==DataImportServiceValidation.State.VALID));
        System.out.println("V5 QA synthetic2000 normalization_ms="+(System.nanoTime()-start)/1_000_000);
        verifyNoInteractions(jdbc);
    }
}
