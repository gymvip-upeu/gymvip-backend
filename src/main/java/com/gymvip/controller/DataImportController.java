package com.gymvip.controller;

import com.gymvip.dto.DataImportDtos.*;
import com.gymvip.model.DataImportPolicy.Dataset;
import com.gymvip.service.DataImportService;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.*;

@RestController
@RequestMapping("/api/v1/data-import")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','ADMIN','GERENTE_GENERAL','GERENTE_SEDE')")
public class DataImportController {
    private final DataImportService imports;
    public DataImportController(DataImportService imports) { this.imports=imports; }

    @GetMapping("/scopes")
    public ImportScopes scopes(Authentication auth) {
        return imports.getImportScopes(auth.getName());
    }

    @GetMapping("/templates/{type}")
    public ResponseEntity<byte[]> template(@PathVariable String type, Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,
            @RequestParam(required=false) String scope,
            @RequestParam(defaultValue="COMPLETO") Dataset dataset) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=GYMVIP_Importacion.xlsx")
            .cacheControl(CacheControl.noStore())
            .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
            .body(imports.getTemplate(type,auth.getName(),organizationId,branchId,scope,dataset));
    }
    @PostMapping(value="/preview",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public DataImportPreviewResponse preview(@RequestParam("file") MultipartFile file, Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,
            @RequestParam(required=false) String decisions,@RequestParam(required=false) String scope) {
        return imports.previewImport(file,auth.getName(),organizationId,branchId,decisions,scope);
    }
    @PostMapping(value="/confirm",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public DataImportResultResponse confirm(@RequestParam("file") MultipartFile file, Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,
            @RequestParam(defaultValue="CREATE_ONLY") String mode,@RequestParam(required=false) String decisions,
            @RequestParam String previewHash,@RequestParam(defaultValue="false") boolean sendInvitations,
            @RequestParam(required=false) String scope) {
        return imports.confirmImport(file,auth.getName(),organizationId,branchId,mode,decisions,previewHash,sendInvitations,scope);
    }
    @PostMapping(value="/corrected-workbook",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<byte[]> corrected(@RequestParam("file") MultipartFile file,Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,
            @RequestParam(required=false) String decisions,@RequestParam String previewHash,@RequestParam(required=false) String scope) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=GYMVIP_CORREGIDO.xlsx")
            .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
            .body(imports.correctedWorkbook(file,auth.getName(),organizationId,branchId,decisions,previewHash,scope));
    }
    @GetMapping("/history")
    public List<ImportHistoryItem> history(Authentication auth,@RequestParam(required=false) UUID organizationId,
            @RequestParam(required=false) UUID branchId,@RequestParam(required=false) String scope) {
        return imports.getImportHistory(auth.getName(),organizationId,branchId,scope);
    }
    @GetMapping("/history/{batchId}")
    public ImportHistoryDetail detail(@PathVariable UUID batchId, Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,
            @RequestParam(required=false) String scope) {
        return imports.getImportHistoryDetail(auth.getName(),organizationId,branchId,scope,batchId);
    }
}
