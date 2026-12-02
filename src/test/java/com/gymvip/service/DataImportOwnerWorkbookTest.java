package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.validator.DataImportRowValidation;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import java.time.*;
import java.util.LinkedHashMap;
import static org.junit.jupiter.api.Assertions.*;

class DataImportOwnerWorkbookTest {
    @Test void all1140OriginalAndCorrectedMembersHaveCanonicalCountry()throws Exception{
        for(String file:new String[]{"owner-global-original.xlsx","owner-global-corrected.xlsx"})check(file,1290,1140);
    }
    @Test void both300MemberSiteWorkbooksValidate()throws Exception{
        for(String file:new String[]{"owner-site-original.xlsx","owner-site-corrected.xlsx"})check(file,300,300);
    }
    private void check(String filename,int total,int members)throws Exception{
        byte[] bytes;try(var in=getClass().getResourceAsStream("/imports/v5/"+filename)){assertNotNull(in);bytes=in.readAllBytes();}
        var upload=DataImportServiceWorkbook.read(new MockMultipartFile("file",filename,
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",bytes));
        assertTrue(upload.issues().isEmpty(),filename+" "+upload.issues());assertEquals(total,upload.rows().size());
        var rows=upload.rows().stream().filter(r->r.sheet().equals("MIEMBROS")).toList();assertEquals(members,rows.size());
        for(var row:rows){
            var values=new LinkedHashMap<>(row.data());
            DataImportRowValidation.validate("MIEMBROS",values,LocalDate.of(2026,12,1),LocalDateTime.of(2026,12,1,12,0),new ObjectMapper());
            assertEquals("PE",values.get("pais"));assertEquals(row.data().get("numero_documento"),values.get("numero_documento"));
        }
    }
}
