package com.gymvip.features.reporting.api;

import com.gymvip.features.reporting.dto.DataImportDtos.*;
import com.gymvip.features.reporting.application.DataImportService;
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

    @GetMapping("/templates/{type}")
    public ResponseEntity<byte[]> template(@PathVariable String type, Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=GYMVIP_Importacion.xlsx")
            .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
            .body(imports.getTemplate(type,auth.getName(),organizationId,branchId));
    }
    @PostMapping(value="/preview",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public DataImportPreviewResponse preview(@RequestParam("file") MultipartFile file, Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,
            @RequestParam(required=false) String decisions) {
        return imports.previewImport(file,auth.getName(),organizationId,branchId,decisions);
    }
    @PostMapping(value="/confirm",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public DataImportResultResponse confirm(@RequestParam("file") MultipartFile file, Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,
            @RequestParam(defaultValue="CREATE_ONLY") String mode,@RequestParam(required=false) String decisions,
            @RequestParam String previewHash,@RequestParam(defaultValue="false") boolean sendInvitations) {
        return imports.confirmImport(file,auth.getName(),organizationId,branchId,mode,decisions,previewHash,sendInvitations);
    }
    @GetMapping("/history")
    public List<ImportHistoryItem> history(Authentication auth,@RequestParam(required=false) UUID organizationId,
            @RequestParam(required=false) UUID branchId) {
        return imports.getImportHistory(auth.getName(),organizationId,branchId);
    }
}
