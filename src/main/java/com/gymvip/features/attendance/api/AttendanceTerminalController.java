package com.gymvip.features.attendance.api;

import com.gymvip.features.attendance.dto.AttendanceDtos.*;
import com.gymvip.features.attendance.application.AttendanceProcessingService;
import com.gymvip.features.attendance.application.AttendanceTerminalService;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/attendance")
public class AttendanceTerminalController {

    private final com.gymvip.security.TenantScopeResolver tenants;
    private final AttendanceTerminalService terminalService;
    private final AttendanceProcessingService processingService;

    public AttendanceTerminalController(
            AttendanceTerminalService terminalService,
            AttendanceProcessingService processingService,
            com.gymvip.security.TenantScopeResolver tenants
    ) {
        this.tenants = tenants;
        this.terminalService = terminalService;
        this.processingService = processingService;
    }

    @GetMapping("/terminals")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE', 'RECEPCION')")
    public List<TerminalDto> listTerminals(@RequestParam(required=false) UUID organizationId,
            @RequestParam(required=false) UUID branchId, Authentication auth) {
        var selected = tenants.operationalScope(auth, organizationId, branchId);
        return terminalService.listTerminals().stream().filter(t -> terminalInScope(t, selected, auth)).toList();
    }

    @PostMapping("/terminals")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE')")
    @ResponseStatus(HttpStatus.CREATED)
    public TerminalDto createTerminal(@Valid @RequestBody TerminalCreateRequest request, @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId, Authentication auth) {
        var selected = tenants.operationalScope(auth, organizationId, branchId != null ? branchId : request.venueId());
        if (selected.branchId() == null || request.venueId() != null && !request.venueId().equals(selected.branchId()))
            throw new IllegalArgumentException("Selecciona una sede válida para la terminal.");
        return terminalService.createTerminal(new TerminalCreateRequest(request.name(), selected.branchId()), auth.getName());
    }

    @PostMapping("/terminals/{id}/activate")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE', 'RECEPCION')")
    public TerminalDto activateTerminal(@PathVariable UUID id, @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId, Authentication auth) {
        requireTerminal(id, tenants.operationalScope(auth, organizationId, branchId), auth);
        return terminalService.activateTerminal(id, auth.getName());
    }

    @PostMapping("/terminals/{id}/deactivate")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE', 'RECEPCION')")
    public TerminalDto deactivateTerminal(@PathVariable UUID id, @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId, Authentication auth) {
        requireTerminal(id, tenants.operationalScope(auth, organizationId, branchId), auth);
        return terminalService.deactivateTerminal(id, auth.getName());
    }

    @GetMapping("/terminals/{id}/challenge")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE', 'RECEPCION')")
    public ChallengeResponse getChallenge(@PathVariable UUID id, @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId, Authentication auth) {
        requireTerminal(id, tenants.operationalScope(auth, organizationId, branchId), auth);
        return terminalService.generateChallenge(id, auth.getName());
    }

    @GetMapping({"/feed", "/terminals/{id}/feed"})
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE', 'RECEPCION')")
    public List<Map<String, Object>> getRecentFeed(
            @PathVariable(required = false) UUID id,
            @RequestParam(defaultValue = "15") int limit,
            @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId, Authentication auth
    ) {
        var selected = tenants.operationalScope(auth, organizationId, branchId);
        if (id != null) requireTerminal(id, selected, auth);
        return processingService.getRecentFeed(limit, selected, id);
    }

    @GetMapping("/agenda")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE', 'RECEPCION')")
    public AgendaPageResponse getAgenda(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) String query,
            @RequestParam(required = false, defaultValue = "TODOS") String method,
            @RequestParam(required = false, defaultValue = "TODOS") String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId, Authentication auth
    ) {
        LocalDate effectiveFrom = from != null ? from : startDate;
        LocalDate effectiveTo = to != null ? to : endDate;
        return processingService.queryAttendanceAgenda(effectiveFrom, effectiveTo, query, method, status, page, size, tenants.operationalScope(auth, organizationId, branchId));
    }

    @GetMapping(value = "/agenda/export", produces = "text/csv")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE')")
    public ResponseEntity<String> exportAgenda(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) String query,
            @RequestParam(required = false, defaultValue = "TODOS") String method,
            @RequestParam(required = false, defaultValue = "TODOS") String status,
            @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId, Authentication auth
    ) {
        LocalDate effectiveFrom = from != null ? from : startDate;
        LocalDate effectiveTo = to != null ? to : endDate;
        String csv = processingService.exportAttendanceCsv(effectiveFrom, effectiveTo, query, method, status, tenants.operationalScope(auth, organizationId, branchId));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"asistencias_" + LocalDate.now() + ".csv\"")
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .body(csv);
    }

    private boolean terminalInScope(TerminalDto terminal, com.gymvip.security.TenantScopeResolver.OperationalScope selected, Authentication auth) {
        UUID branch = terminal.venueId() == null ? com.gymvip.security.TenantScopeResolver.DEFAULT_BRANCH_ID : terminal.venueId();
        if (selected.branchId() != null && !selected.branchId().equals(branch)) return false;
        try {
            tenants.operationalScopeForActor(tenants.resolveActor(auth), selected.organizationId(), branch);
            return true;
        } catch (org.springframework.security.access.AccessDeniedException denied) { return false; }
    }
    private void requireTerminal(UUID id, com.gymvip.security.TenantScopeResolver.OperationalScope selected, Authentication auth) {
        if (!terminalInScope(terminalService.getTerminal(id), selected, auth))
            throw new org.springframework.security.access.AccessDeniedException("Terminal fuera de la empresa o sede seleccionada.");
    }

}
