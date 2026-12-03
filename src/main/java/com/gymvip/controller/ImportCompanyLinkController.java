package com.gymvip.controller;

import com.gymvip.service.ImportCompanyLinkService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
public class ImportCompanyLinkController {
    private final ImportCompanyLinkService links;
    public ImportCompanyLinkController(ImportCompanyLinkService links) { this.links=links; }

    public record Input(@NotNull UUID companyRequestId) {}

    @GetMapping("/api/v1/data-import/batches/{batchId}/companies/{companyCode}/link")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<ImportCompanyLinkService.Detail> detail(@PathVariable UUID batchId,@PathVariable String companyCode,
            Authentication auth) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(links.detail(auth.getName(),batchId,companyCode));
    }

    @PostMapping("/api/v1/data-import/batches/{batchId}/companies/{companyCode}/link")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<ImportCompanyLinkService.Receipt> link(@PathVariable UUID batchId,@PathVariable String companyCode,
            @Valid @RequestBody Input input,Authentication auth) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(links.link(auth.getName(),batchId,companyCode,input.companyRequestId()));
    }
}
