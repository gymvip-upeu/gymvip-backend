package com.gymvip.controller;

import com.gymvip.service.OperationsAnalyticsService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/analytics")
public class OperationsAnalyticsController {
    private final OperationsAnalyticsService service;
    public OperationsAnalyticsController(OperationsAnalyticsService service) { this.service = service; }

    @GetMapping("/operations")
    @PreAuthorize("hasAuthority('reports.read')")
    public ResponseEntity<OperationsAnalyticsService.Report> report(Authentication auth,
            @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId,
            @RequestParam(required=false) LocalDate from, @RequestParam(required=false) LocalDate until) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.report(auth, organizationId, branchId, from, until));
    }
}
