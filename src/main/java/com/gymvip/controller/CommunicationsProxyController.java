package com.gymvip.controller;

import com.gymvip.service.ScopedCommunicationsHistory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/communications")
public class CommunicationsProxyController {
    private final ScopedCommunicationsHistory history;
    public CommunicationsProxyController(ScopedCommunicationsHistory history) { this.history = history; }
    @GetMapping
    public ResponseEntity<?> getCommunications(Authentication auth,
            @RequestParam(required=false) UUID organizationId,
            @RequestParam(required=false) UUID branchId,
            @RequestParam(required=false) String status,
            @RequestParam(required=false) String channel,
            @RequestParam(required=false) String search,
            @RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size) {
        return ResponseEntity.ok(history.list(auth, organizationId, branchId, status, channel, search, page, size));
    }
    @PostMapping("/{id}/retry")
    public ResponseEntity<?> retryCommunication(Authentication auth, @PathVariable UUID id,
            @RequestParam(required=false) UUID organizationId,
            @RequestParam(required=false) UUID branchId) {
        history.verifyRetryOwnership(auth, organizationId, branchId, id);
        return ResponseEntity.status(409).body(Map.of("code", "RETRY_NOT_AVAILABLE",
                "message", "El reintento no está habilitado para este registro. No se ha enviado otro mensaje."));
    }
}
