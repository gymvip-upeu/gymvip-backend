package com.gymvip.controller;

import com.gymvip.service.MemberPlanRequestService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Solicitudes de planes realizadas por la cuenta de socio autenticada. */
@RestController
@RequestMapping("/api/v1/member-app/plan-requests")
@PreAuthorize("hasRole('CLIENTE')")
public class MemberPlanRequestController {
    public record CreateInput(@NotNull UUID planId) {}

    private final MemberPlanRequestService service;

    public MemberPlanRequestController(MemberPlanRequestService service) {
        this.service = service;
    }

    @GetMapping("/current")
    public ResponseEntity<MemberPlanRequestService.RequestResponse> current(Authentication auth) {
        var request = service.currentForMember(auth.getName());
        return request == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(request);
    }

    @PostMapping
    public ResponseEntity<MemberPlanRequestService.RequestResponse> submit(
            @Valid @RequestBody CreateInput input,
            Authentication auth
    ) {
        var result = service.submitForMember(auth.getName(), input.planId());
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.request());
    }
}
