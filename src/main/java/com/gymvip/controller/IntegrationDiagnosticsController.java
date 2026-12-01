package com.gymvip.controller;

import com.gymvip.dto.IntegrationDiagnostics.Snapshot;
import com.gymvip.service.IntegrationDiagnosticsService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/system/integrations")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class IntegrationDiagnosticsController {
    private final IntegrationDiagnosticsService diagnostics;
    public IntegrationDiagnosticsController(IntegrationDiagnosticsService diagnostics){this.diagnostics=diagnostics;}
    @GetMapping
    public ResponseEntity<Snapshot> snapshot(){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(diagnostics.snapshot());
    }
    @PostMapping("/checks/{provider}")
    public ResponseEntity<Snapshot> check(@PathVariable String provider){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(diagnostics.check(provider));
    }
}
