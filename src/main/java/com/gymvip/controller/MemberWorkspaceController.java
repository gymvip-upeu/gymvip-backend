package com.gymvip.controller;

import com.gymvip.service.MemberWorkspaceService;
import com.gymvip.service.CoverageService;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/members")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN','GERENTE','RECEPCION')")
@org.springframework.transaction.annotation.Transactional
public class MemberWorkspaceController {
    private final MemberWorkspaceService service;
    private final CoverageService coverage;
    private final com.gymvip.security.MemberOperationScopeGuard scopes;
    public MemberWorkspaceController(MemberWorkspaceService service,CoverageService coverage,com.gymvip.security.MemberOperationScopeGuard scopes) {this.service=service;this.coverage=coverage;this.scopes=scopes;}
    @PostMapping public ResponseEntity<MemberWorkspaceService.Registered> register(@Valid @RequestBody MemberWorkspaceService.Registration request,Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        var scope=scopes.scope(auth,organizationId,branchId);
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(service.register(request,auth.getName(),scopes.registrationBranch(auth,scope)));
    }
    @GetMapping("/overview") public Map<UUID,Object> overview(@RequestParam List<UUID> ids,Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        if(ids.size()>20) throw new IllegalArgumentException("Consulta hasta 20 miembros por página.");
        var scope=scopes.scope(auth,organizationId,branchId);
        for(UUID id:ids)scopes.requireClient(id,scope,false);
        Map<UUID,Object> result=new LinkedHashMap<>();for(UUID id:ids) result.put(id,coverage.verify(id,scope));return result;
    }
    @GetMapping("/{id}") public Map<String,Object> workspace(@PathVariable UUID id,Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scopes.requireClient(id,scopes.scope(auth,organizationId,branchId),false);return service.workspace(id);
    }
    @PostMapping("/{id}/app-access") public ResponseEntity<MemberWorkspaceService.Credentials> access(@PathVariable UUID id,Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scopes.requireClient(id,scopes.scope(auth,organizationId,branchId),true);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.provision(id,auth.getName()));
    }
    @PatchMapping("/{id}/status") @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE')")
    public Object status(@PathVariable UUID id,@Valid @RequestBody MemberWorkspaceService.StatusChange request,Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scopes.requireClient(id,scopes.scope(auth,organizationId,branchId),true);return service.status(id,request,auth.getName());
    }
    @GetMapping("/{id}/attendance") public Object attendance(@PathVariable UUID id,Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scopes.requireClient(id,scopes.scope(auth,organizationId,branchId),false);return service.attendanceHistory(id);
    }
    @PostMapping("/{id}/attendance") public Object attend(@PathVariable UUID id,Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scopes.requireClient(id,scopes.scope(auth,organizationId,branchId),true);return service.checkIn(id,auth.getName());
    }
    @PostMapping("/{id}/periods/{period}/cancel") @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE_SEDE','ADMIN', 'GERENTE')")
    public Object cancel(@PathVariable UUID id,@PathVariable UUID period,@Valid @RequestBody MemberWorkspaceService.Cancellation request,Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        scopes.requireClient(id,scopes.scope(auth,organizationId,branchId),true);
        service.cancel(id,period,request,auth.getName());return Map.of("cancelled",true,"periodId",period);
    }
}
