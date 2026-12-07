package com.gymvip.controller;

import com.gymvip.dto.SupplementPosRequest;
import com.gymvip.dto.SupplementOrderDtos.OrderDetailDto;
import com.gymvip.service.SupplementPosService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/orders/pos")
public class SupplementPosController {
    private final SupplementPosService service;
    public SupplementPosController(SupplementPosService service){this.service=service;}
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('orders.dispatch') and hasAuthority('payments.create') and hasAnyRole('ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL','GERENTE_SEDE','RECEPCION','CAJERO') and !hasAnyRole('SUPER_ADMIN','SOPORTE_PLATAFORMA')")
    public OrderDetailDto create(@Valid @RequestBody SupplementPosRequest request,Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId){
        return service.create(auth,organizationId,branchId,request);
    }
}
