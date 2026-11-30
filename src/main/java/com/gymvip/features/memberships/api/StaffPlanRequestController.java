package com.gymvip.features.memberships.api;
import com.gymvip.features.memberships.application.MembershipPlanRequestService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController
@RequestMapping("/api/v1/membership-plan-requests")
@PreAuthorize("hasAuthority('memberships.read') and hasAuthority('memberships.create') and !hasRole('CLIENTE')")
public class StaffPlanRequestController {
    private final MembershipPlanRequestService service;
    public StaffPlanRequestController(MembershipPlanRequestService service){this.service=service;}
    public record Review(@NotBlank String status,@NotBlank @Size(max=500) String note){}
    @GetMapping public List<Map<String,Object>> list(Authentication auth){return service.list(auth.getName());}
    @PatchMapping("/{id}") public void review(@PathVariable UUID id,@Valid @RequestBody Review request,Authentication auth){service.review(auth.getName(),id,request.status(),request.note());}
}
