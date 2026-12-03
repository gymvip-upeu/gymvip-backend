package com.gymvip.controller;

import com.gymvip.dto.BranchManager.Change;
import com.gymvip.dto.BranchManager.View;
import com.gymvip.service.BranchManagerService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/enterprise/branches/{branchId}/manager")
@PreAuthorize("hasAuthority('branches.manage')")
public class BranchManagerController {
    private final BranchManagerService service;
    public BranchManagerController(BranchManagerService service) { this.service=service; }

    @GetMapping
    public ResponseEntity<View> get(@PathVariable UUID branchId,@RequestParam(required=false) UUID organizationId,Authentication auth) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(auth.getName(),organizationId,branchId));
    }

    @PutMapping
    public ResponseEntity<View> assign(@PathVariable UUID branchId,@RequestParam(required=false) UUID organizationId,
                                       @Valid @RequestBody Change change,Authentication auth) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.assign(auth.getName(),organizationId,branchId,change.managerAccountId(),change.expectedRevision()));
    }
}
