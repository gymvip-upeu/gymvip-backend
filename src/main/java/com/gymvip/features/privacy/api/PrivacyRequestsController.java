package com.gymvip.features.privacy.api;

import com.gymvip.features.privacy.application.PrivacyRequestService;
import com.gymvip.security.BoundedAttemptStore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.security.Principal;
import java.time.*;
import java.util.*;

@RestController
public class PrivacyRequestsController {
    private final PrivacyRequestService service;
    private final BoundedAttemptStore intake = new BoundedAttemptStore(Clock.systemUTC(),10000,Duration.ofMinutes(10));
    public PrivacyRequestsController(PrivacyRequestService service) {this.service=service;}
    public record Create(@NotNull UUID requestId,@NotBlank @Size(min=3,max=160) String fullName,
        @NotBlank @Email @Size(max=254) String email,@Size(max=2000) String reason,@AssertTrue boolean consent) {}
    public record Lookup(@NotNull UUID trackingCode,@NotBlank @Email @Size(max=254) String email) {}
    public record Review(@Min(0) int version,@NotBlank String status,@NotNull @Size(max=200) String verificationReference,
        @NotNull @Size(max=200) String responseReference) {}
    private void limit(HttpServletRequest request,String bucket,int count) {
        // remoteAddr is deliberately used: untrusted X-Forwarded-For must not bypass this budget.
        if(!intake.tryAcquire(bucket+":"+request.getRemoteAddr(),count))
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Espere unos minutos antes de volver a intentar.");
    }
    @PostMapping("/api/v1/public/privacy-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public PrivacyRequestService.Receipt create(@Valid @RequestBody Create body,HttpServletRequest request) {
        limit(request,"create",10);
        return service.submit(body.requestId(),body.fullName(),body.email(),body.reason());
    }
    @PostMapping("/api/v1/public/privacy-requests/status")
    public PrivacyRequestService.Receipt status(@Valid @RequestBody Lookup body,HttpServletRequest request) {
        limit(request,"lookup",30);
        return service.status(body.trackingCode(),body.email()).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"No se encontró una constancia con esos datos."));
    }
    @GetMapping("/api/v1/platform/privacy-requests")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public List<PrivacyRequestService.Case> list(@RequestParam(required=false) String status,
        @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {return service.list(status,page,size);}
    @PatchMapping("/api/v1/platform/privacy-requests/{id}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void review(@PathVariable UUID id,@Valid @RequestBody Review body,Principal actor) {
        service.review(id,body.version(),body.status(),body.verificationReference(),body.responseReference(),actor.getName());
    }
}
