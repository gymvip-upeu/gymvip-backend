package com.gymvip.features.payments.api;

import com.gymvip.features.payments.application.CommissionCollectionService;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
public class CommissionCollectionController {
    private final CommissionCollectionService collections;
    public CommissionCollectionController(CommissionCollectionService collections) {
        this.collections=collections;
    }

    @PostMapping("/api/v1/platform/commission-ledger/{id}/settlements")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String,Object> record(@PathVariable UUID id,@RequestBody CommissionCollectionService.Evidence evidence,
                                     Authentication auth) {
        return collections.record(auth.getName(),id,evidence);
    }

    @GetMapping("/api/v1/organization/commission-settlements")
    @PreAuthorize("hasAuthority('reports.read') and hasAuthority('payments.read')")
    public List<Map<String,Object>> list(@RequestParam(required=false) UUID organizationId,Authentication auth) {
        return collections.list(auth.getName(),organizationId);
    }
}
