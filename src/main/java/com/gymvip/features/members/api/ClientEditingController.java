package com.gymvip.features.members.api;

import com.gymvip.features.members.dto.UpdateClientRequest;
import com.gymvip.features.members.dto.ClientChangeResponse;
import com.gymvip.features.members.dto.ClientDetailResponse;
import com.gymvip.shared.dto.PageResponse;
import com.gymvip.features.members.application.ClientEditingService;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/clients")
public class ClientEditingController {
    private final ClientEditingService service;
    public ClientEditingController(ClientEditingService service) { this.service=service; }
    @PutMapping("/{id}") @PreAuthorize("hasAnyRole('ADMIN','GERENTE','RECEPCION')")
    public ClientDetailResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateClientRequest request, Authentication actor) {
        return service.update(id,request,actor.getName());
    }
    @GetMapping("/{id}/changes") @PreAuthorize("hasAnyRole('ADMIN','GERENTE','AUDITOR')")
    public PageResponse<ClientChangeResponse> history(@PathVariable UUID id,@RequestParam(defaultValue="0") int page,
                                                     @RequestParam(defaultValue="20") int size) {
        return PageResponse.from(service.history(id,page,size));
    }
}
