package com.gymvip.features.organization.api;
import com.gymvip.features.organization.application.CommercialChangeService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;
@RestController
public class CommercialChangeController {
    private final CommercialChangeService changes;
    public CommercialChangeController(CommercialChangeService changes) { this.changes=changes; }
    @GetMapping("/api/v1/organization/commercial-changes")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','ADMIN')")
    public List<CommercialChangeService.Change> list(@RequestParam(required=false) UUID organizationId,Authentication auth) {
        return changes.list(auth.getName(),organizationId);
    }
    @GetMapping("/api/v1/organization/commercial-changes/notices")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','ADMIN')")
    public List<java.util.Map<String,Object>> notices(Authentication auth) {
        return changes.notices(auth.getName());
    }
    @PostMapping("/api/v1/platform/commercial-changes")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public CommercialChangeService.Change propose(@RequestBody CommercialChangeService.Proposal request,Authentication auth) {
        return changes.propose(auth.getName(),request);
    }
    public record Acceptance(@Min(1) int version,@AssertTrue boolean termsAccepted) {}
    @PostMapping("/api/v1/organization/commercial-changes/{id}/accept")
    @PreAuthorize("hasAnyRole('ADMIN_EMPRESA','ADMIN')")
    public CommercialChangeService.Change accept(@PathVariable UUID id,@Valid @RequestBody Acceptance request,Authentication auth) {
        return changes.accept(auth.getName(),id,request.version(),request.termsAccepted());
    }
    public record Question(@NotBlank @Size(min=8,max=2000) String message) {}
    @PostMapping("/api/v1/organization/commercial-changes/{id}/questions")
    @PreAuthorize("hasAnyRole('ADMIN_EMPRESA','ADMIN')")
    public CommercialChangeService.Change question(@PathVariable UUID id,@Valid @RequestBody Question request,Authentication auth) {
        return changes.question(auth.getName(),id,request.message());
    }
}
